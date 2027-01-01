package ofc.engine

/**
 * State of one hand between two players plus the machinery to play it out
 * with the value network. Used for self-play, for search rollouts and as the
 * live game state.
 *
 * A player flagged [hidden] is in fantasyland: their board is set all at
 * once and is invisible to the opponent until showdown.
 */
class Sim(val net: Net?, seed: Long) {
    val rng = Rng(seed)
    val boards = arrayOf(Board(), Board())
    val disc = arrayOf(IntArray(4), IntArray(4))
    val nDisc = IntArray(2)
    val hidden = BooleanArray(2)
    private val h1 = net?.h1 ?: 0
    val acc = arrayOf(FloatArray(h1), FloatArray(h1))
    private val scratch = net?.let { Net.Scratch(it) }
    private val fin = arrayOf(Final(), Final())
    private val feats = IntArray(8)
    val vals = FloatArray(256)
    val acts = IntArray(256)
    var nActs = 0

    fun reset(hidden0: Boolean = false, hidden1: Boolean = false) {
        boards[0].clear(); boards[1].clear()
        nDisc[0] = 0; nDisc[1] = 0
        hidden[0] = hidden0; hidden[1] = hidden1
        if (net != null) {
            net.initAcc(acc[0]); net.initAcc(acc[1])
            if (hidden1) net.add(acc[0], Feat.OPP_FANTASY)
            if (hidden0) net.add(acc[1], Feat.OPP_FANTASY)
        }
    }

    fun copyFrom(o: Sim) {
        for (p in 0..1) {
            boards[p].copyFrom(o.boards[p])
            nDisc[p] = o.nDisc[p]
            System.arraycopy(o.disc[p], 0, disc[p], 0, 4)
            hidden[p] = o.hidden[p]
            System.arraycopy(o.acc[p], 0, acc[p], 0, h1)
        }
    }

    /**
     * Copies what player [p] can see of [o]: both boards (unless the opponent
     * is hidden) and p's own discards.
     */
    fun copyViewFrom(o: Sim, p: Int) {
        reset(o.hidden[0], o.hidden[1])
        val q = 1 - p
        for (r in 0..2) for (i in 0 until o.boards[p].n[r]) place(p, r, o.boards[p].c[Board.OFF[r] + i])
        for (i in 0 until o.nDisc[p]) discard(p, o.disc[p][i])
        if (!o.hidden[q]) {
            for (r in 0..2) for (i in 0 until o.boards[q].n[r]) place(q, r, o.boards[q].c[Board.OFF[r] + i])
        }
    }

    fun place(p: Int, row: Int, card: Int) {
        boards[p].add(row, card)
        if (net != null) {
            net.add(acc[p], Feat.my(row, card))
            if (!hidden[p]) net.add(acc[1 - p], Feat.opp(row, card))
        }
    }

    fun discard(p: Int, card: Int) {
        disc[p][nDisc[p]++] = card
        net?.add(acc[p], Feat.discard(card))
    }

    /** Sets a fantasyland player's complete board (invisible to the opponent's network). */
    fun setFantasyBoard(p: Int, b: Board) {
        boards[p].copyFrom(b)
    }

    fun apply(p: Int, action: Int, cards: IntArray, off: Int, k: Int) {
        for (i in 0 until k) {
            val d = Actions.dest(action, i)
            if (d == Actions.DISCARD) discard(p, cards[off + i]) else place(p, d, cards[off + i])
        }
    }

    /**
     * Lists player [p]'s legal actions for the dealt cards into [acts] and
     * their network values into [vals]. Returns the index of the best one.
     */
    fun evaluate(p: Int, cards: IntArray, off: Int, k: Int): Int {
        val all = Actions.forCards(k)
        val b = boards[p]
        var n = 0
        var best = 0
        for (a in all) {
            if (!Actions.isLegal(a, b)) continue
            acts[n] = a
            if (net != null) {
                for (i in 0 until k) {
                    val d = Actions.dest(a, i)
                    val c = cards[off + i]
                    feats[i] = if (d == Actions.DISCARD) Feat.discard(c) else Feat.my(d, c)
                }
                val v = net.eval(acc[p], feats, k, scratch!!)
                vals[n] = v
                if (v > vals[best]) best = n
            } else {
                vals[n] = 0f
            }
            n++
        }
        nActs = n
        return best
    }

    /**
     * Picks and applies an action for player [p]: the network's favourite, or
     * a softmax sample at temperature [temp] (in points) when temp > 0.
     */
    fun chooseAndApply(p: Int, cards: IntArray, off: Int, k: Int, temp: Float): Int {
        var pick = evaluate(p, cards, off, k)
        if (net == null) {
            pick = rng.nextInt(nActs)
        } else if (temp > 0f) {
            val vmax = vals[pick]
            var sum = 0.0
            for (i in 0 until nActs) sum += Math.exp(((vals[i] - vmax) / temp).toDouble())
            var u = rng.nextFloat() * sum
            for (i in 0 until nActs) {
                u -= Math.exp(((vals[i] - vmax) / temp).toDouble())
                if (u <= 0) { pick = i; break }
            }
        }
        val a = acts[pick]
        apply(p, a, cards, off, k)
        return a
    }

    /**
     * The last move of the hand: the opponent is finished, so [p] simply takes
     * whichever placement scores best. Applies it and returns the action.
     */
    fun chooseFinalExact(p: Int, cards: IntArray, off: Int): Int {
        val b = boards[p]
        var bestA = -1
        var bestV = Float.NEGATIVE_INFINITY
        for (a in Actions.STREET) {
            if (!Actions.isLegal(a, b)) continue
            for (i in 0 until 3) { val d = Actions.dest(a, i); if (d != Actions.DISCARD) b.add(d, cards[off + i]) }
            val v = if (p == 0) result0() else -result0()
            for (i in 2 downTo 0) { val d = Actions.dest(a, i); if (d != Actions.DISCARD) b.removeLast(d) }
            if (v > bestV) { bestV = v; bestA = a }
        }
        apply(p, bestA, cards, off, 3)
        return bestA
    }

    /** Active features of the current position from [p]'s point of view. */
    fun features(p: Int, out: IntArray): Int {
        var n = 0
        val q = 1 - p
        for (r in 0..2) for (i in 0 until boards[p].n[r]) out[n++] = Feat.my(r, boards[p].c[Board.OFF[r] + i])
        for (i in 0 until nDisc[p]) out[n++] = Feat.discard(disc[p][i])
        if (hidden[q]) {
            out[n++] = Feat.OPP_FANTASY
        } else {
            for (r in 0..2) for (i in 0 until boards[q].n[r]) out[n++] = Feat.opp(r, boards[q].c[Board.OFF[r] + i])
        }
        return n
    }

    fun finals(): Array<Final> {
        fin[0].set(boards[0], hidden[0])
        fin[1].set(boards[1], hidden[1])
        return fin
    }

    /** Hand result for player 0 in points, including the value of fantasyland. */
    fun result0(): Float {
        val f = finals()
        var v = Scoring.score(f[0], f[1]).toFloat()
        if (f[0].fantasy) v += Rules.fantasyValue
        if (f[1].fantasy) v -= Rules.fantasyValue
        return v
    }
}
