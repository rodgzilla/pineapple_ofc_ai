package ofc.engine

/** A position to solve: find the best placement of [dealt]. */
class Puzzle(
    /** The solver's board and the opponent's, as the solver sees them. */
    val hero: Board,
    val opponent: Board,
    val heroDiscards: IntArray,
    val dealt: IntArray,
    val street: Int,
    val heroFirst: Boolean,
    /** Every legal move, best first, with its expected value in points. */
    val actions: IntArray,
    val values: FloatArray,
    val rollouts: IntArray,
    /** Moves that count as correct: the best one and any that are indistinguishable from it. */
    val accepted: Set<Int>,
    /** Points lost by the best move that is not accepted. */
    val gap: Float,
    /** Playout profiles for the moves a player is likely to try, keyed by action. */
    val profiles: MutableMap<Int, Profile> = HashMap(),
    /** The values were computed exactly (every remaining draw enumerated) rather than sampled. */
    val exact: Boolean = false,
) {
    /** The first move that is not accepted as correct. */
    val runnerUp get() = actions.first { it !in accepted }

    val best get() = actions[0]
    fun lossOf(action: Int): Float {
        if (action in accepted) return 0f
        val i = actions.indexOf(action)
        return (values[0] - values[i]).coerceAtLeast(0f)
    }
}

/**
 * Builds training puzzles. Both players reach the position by playing the
 * search's choice on every earlier street; the position itself is then
 * analysed far more deeply than in normal play. A puzzle is only kept when
 * the answer is trustworthy: every other move is either statistically worse
 * than the best one or so close to it that it is accepted as correct too.
 */
class PuzzleGenerator(private val net: Net, tables: RowTables, threads: Int, seed: Long) {
    /** Search used to play the moves leading up to the puzzle. */
    private val lineSearch = Searcher(net, tables, threads)
    /** Search used to solve the puzzle: wide shortlist, slow to discard candidates. */
    private val deepSearch = Searcher(net, tables, threads).apply {
        maxCandidates = 12
        priorMargin = 10f
        eliminationZ = 4.0
    }
    private val rng = Rng(seed)
    private val sim = Sim(net, seed xor 0x2545F491L)
    private val deck = IntArray(52) { it }

    /** Streets puzzles are drawn from (repeats set the mix). */
    var streets = intArrayOf(1, 1, 2, 2, 2, 3, 3, 3, 4, 4, 4, 5)
    /** Playouts behind each move's explanation profile. */
    var profileSeeds = 2000
    var lineSeeds = 384
    var deepSeeds = 6000
    /** A move within this many points of the best counts as equally good. */
    var equalMargin = 0.15f
    /**
     * A move must be at least this far behind to count as clearly worse. Smaller
     * differences are within the engine's own modelling error, so positions that
     * hinge on them are discarded rather than presented as having one right answer.
     */
    var clearMargin = 0.4f
    /** The same two margins for positions that are solved exactly. */
    var exactEqualMargin = 0.02f
    var exactClearMargin = 0.2f
    /** How many standard errors a worse move must be behind to count as settled. */
    var settledZ = 3.0f
    /** Skip positions where the runner-up is this far behind: too obvious to be worth solving. */
    var obviousGap = 3.0f

    @Volatile
    var cancelled = false

    fun shutdown() { lineSearch.shutdown(); deepSearch.shutdown() }

    /** Tries random hands until a trustworthy puzzle is found (or [cancelled]); null only if cancelled. */
    fun next(): Puzzle? {
        while (!cancelled) attempt()?.let { return it }
        return null
    }

    private fun attempt(): Puzzle? {
        rng.shuffle(deck)
        val hero = 0
        // later streets come up a little less often: they have fewer real decisions
        val street = streets[rng.nextInt(streets.size)]
        // Acting last on the final street is arithmetic, not strategy: on street 5 the solver acts first.
        val first = if (street == 5) hero else rng.nextInt(2)
        sim.reset()
        var pos = 0
        for (s in 1..5) {
            val k = if (s == 1) 5 else 3
            for (t in 0..1) {
                val p = if (t == 0) first else 1 - first
                if (cancelled) return null
                if (p == hero && s == street) return solve(pos, k, s, first == hero)
                val a = lineSearch.search(sim, p, deck, pos, k, 20_000, lineSeeds).best
                sim.apply(p, a, deck, pos, k)
                pos += k
            }
        }
        return null
    }

    private fun solve(pos: Int, k: Int, street: Int, heroFirst: Boolean): Puzzle? {
        val res = deepSearch.search(sim, 0, deck, pos, k, 120_000, deepSeeds)
        val n = res.actions.size
        if (n < 2) return null
        // Exact values carry no sampling error, so much smaller differences are meaningful.
        val equalMargin = if (res.exact) exactEqualMargin else equalMargin
        val clearMargin = if (res.exact) exactClearMargin else clearMargin
        val accepted = HashSet<Int>()
        accepted.add(res.best)
        var gap = Float.MAX_VALUE
        for (i in 1 until n) {
            val loss = res.values[0] - res.values[i]
            if (res.rollouts[i] == 0) {
                // Never rolled out: the network put it far behind every shortlisted move.
                if (loss < clearMargin) return null
                gap = minOf(gap, loss)
                continue
            }
            val se = res.deficitSe[i]
            when {
                loss < equalMargin && res.rollouts[i] == res.rollouts[0] -> accepted.add(res.actions[i])
                loss >= clearMargin && loss > settledZ * se -> gap = minOf(gap, loss)
                else -> return null // cannot tell whether this move is worse: not a fair puzzle
            }
        }
        if (gap == Float.MAX_VALUE || gap > obviousGap) return null
        // Profile the plausible moves now so the explanation is instant later.
        val toProfile = (0 until n).filter { res.rollouts[it] > 0 }.take(8).map { res.actions[it] }.toIntArray()
        val profs = deepSearch.profile(sim, 0, deck, pos, k, toProfile, profileSeeds)
        val profiles = HashMap<Int, Profile>()
        for (i in toProfile.indices) profiles[toProfile[i]] = profs[i]
        return Puzzle(
            sim.boards[0].copy(), sim.boards[1].copy(), sim.disc[0].copyOf(sim.nDisc[0]),
            IntArray(k) { deck[pos + it] }, street, heroFirst,
            res.actions, res.values, res.rollouts, accepted, gap, profiles, res.exact,
        )
    }

    /**
     * Explains [puzzle]'s best move against [chosen] (or against the runner-up
     * when [chosen] was correct). A move nobody expected is profiled on the spot.
     */
    fun explain(puzzle: Puzzle, chosen: Int): Explanation {
        val correct = chosen in puzzle.accepted
        val other = if (correct) puzzle.runnerUp else chosen
        val best = puzzle.profiles.getValue(puzzle.best)
        val prof = puzzle.profiles.getOrPut(other) {
            val s = Sim(net, 1)
            s.reset()
            for (p in 0..1) {
                val b = if (p == 0) puzzle.hero else puzzle.opponent
                for (r in 0..2) for (c in b.row(r)) s.place(p, r, c)
            }
            for (c in puzzle.heroDiscards) s.discard(0, c)
            deepSearch.profile(s, 0, puzzle.dealt, 0, puzzle.dealt.size, intArrayOf(other), 600)[0]
        }
        return Explainer.explain(best, prof, !correct)
    }
}
