package ofc.engine

/** One player's side of a finished hand. */
class RowResult(val value: Int, val royalty: Int, val outcome: Int /* +1 win, 0 tie, -1 loss */)

class Showdown(
    val foul: BooleanArray,
    val rows: Array<Array<RowResult>>,   // [player][row]
    val royalties: IntArray,
    val scooped: Int,                    // player who scooped, or -1
    /** Points won by player 0 (the human). */
    val points: Int,
    val fantasyNext: BooleanArray,
)

/**
 * A heads-up match between the human (player 0) and the AI (player 1): deals
 * hands, enforces turn order, handles fantasyland and scoring. No Android
 * dependencies; the UI drives it and runs the AI calls off the main thread.
 */
class Game(val net: Net, val tables: RowTables, seed: Long) {
    companion object {
        const val HUMAN = 0
        const val AI = 1
    }

    private val rng = Rng(seed)
    val sim = Sim(net, seed xor 0x5DEECE66DL)
    private val solver = FlSolver(tables)
    private val deck = IntArray(52) { it }
    private var deckPos = 0

    var handNumber = 0; private set
    /** Running total for the human, in points. */
    var total = 0
    /** Who is in fantasyland this hand. */
    val fantasy = BooleanArray(2)
    private val fantasyNext = BooleanArray(2)
    /** Player who acts first this hand. */
    var first = AI; private set

    private val turnPlayer = ArrayList<Int>()
    private val turnCards = ArrayList<Int>()
    private var turn = 0

    /** Cards dealt to the player to act. */
    var dealt = IntArray(0); private set
    var showdown: Showdown? = null; private set
    /** The AI's last move, for display: cards and where each went. */
    var lastAiCards = IntArray(0); private set
    var lastAiAction = 0; private set

    val handOver get() = turn >= turnPlayer.size
    val toAct get() = if (handOver) -1 else turnPlayer[turn]
    /** 1..5, or 0 when setting a fantasyland hand. */
    val street: Int
        get() {
            if (handOver) return 5
            val k = turnCards[turn]
            if (k == Rules.FANTASY_CARDS) return 0
            val n = sim.boards[turnPlayer[turn]].count()
            return if (n == 0) 1 else (n - 5) / 2 + 2
        }

    fun restore(handNumber: Int, total: Int, humanFantasy: Boolean, aiFantasy: Boolean) {
        this.handNumber = handNumber
        this.total = total
        fantasyNext[HUMAN] = humanFantasy
        fantasyNext[AI] = aiFantasy
    }

    val nextHandFantasy get() = fantasyNext.copyOf()

    fun startHand() {
        handNumber++
        first = if (handNumber % 2 == 1) HUMAN else AI
        fantasy[0] = fantasyNext[0]; fantasy[1] = fantasyNext[1]
        fantasyNext.fill(false)
        showdown = null
        lastAiCards = IntArray(0)
        rng.shuffle(deck)
        deckPos = 0
        sim.reset(fantasy[0], fantasy[1])
        turnPlayer.clear(); turnCards.clear(); turn = 0

        // The AI's fantasyland hand is set immediately and stays face down.
        if (fantasy[AI]) {
            val hand = draw(Rules.FANTASY_CARDS)
            val b = Board()
            solver.solve(hand, b)
            sim.setFantasyBoard(AI, b)
        }
        if (fantasy[HUMAN]) { turnPlayer.add(HUMAN); turnCards.add(Rules.FANTASY_CARDS) }
        for (street in 1..5) {
            val k = if (street == 1) 5 else 3
            for (t in 0..1) {
                val p = if (t == 0) first else 1 - first
                if (!fantasy[p]) { turnPlayer.add(p); turnCards.add(k) }
            }
        }
        dealNext()
    }

    private fun draw(k: Int): IntArray {
        val out = IntArray(k) { deck[deckPos + it] }
        deckPos += k
        return out
    }

    private fun dealNext() {
        if (handOver) {
            dealt = IntArray(0)
            finish()
        } else {
            dealt = draw(turnCards[turn])
        }
    }

    /**
     * Validates the human's placement: one destination per dealt card
     * (row 0..2 or [Actions.DISCARD]). Returns null if legal, else the reason.
     */
    fun checkHuman(dests: IntArray): String? {
        if (toAct != HUMAN) return "Not your turn"
        if (dests.size != dealt.size) return "Place every card"
        val k = dealt.size
        val wantDiscards = if (k == 5) 0 else 1
        if (dests.count { it == Actions.DISCARD } != wantDiscards) {
            return if (wantDiscards == 0) "All five cards must be placed" else "Discard exactly one card"
        }
        val b = sim.boards[HUMAN]
        for (r in 0..2) if (dests.count { it == r } > b.free(r)) return "Too many cards in a row"
        return null
    }

    fun humanMove(dests: IntArray) {
        check(checkHuman(dests) == null)
        for (i in dests.indices) {
            if (dests[i] == Actions.DISCARD) sim.discard(HUMAN, dealt[i]) else sim.place(HUMAN, dests[i], dealt[i])
        }
        turn++
        dealNext()
    }

    /** Thinks for up to [timeMs] and plays the AI's move. Call off the main thread. */
    fun aiMove(searcher: Searcher, timeMs: Long): Searcher.Result {
        check(toAct == AI)
        val cards = dealt
        val res = searcher.search(sim, AI, cards, 0, cards.size, timeMs)
        sim.apply(AI, res.best, cards, 0, cards.size)
        lastAiCards = cards
        lastAiAction = res.best
        turn++
        dealNext()
        return res
    }

    /**
     * Rates every legal move for the human's current cards, always including
     * [chosen] if given. Uses only what the human can see.
     */
    fun analyzeHuman(searcher: Searcher, timeMs: Long, chosen: Int = -1): Searcher.Result {
        check(toAct == HUMAN && dealt.size != Rules.FANTASY_CARDS)
        return searcher.search(sim, HUMAN, dealt, 0, dealt.size, timeMs, include = chosen)
    }

    /** Best fantasyland arrangement of the human's current cards and its value. */
    fun solveHumanFantasy(): Pair<IntArray, Float> {
        check(toAct == HUMAN && dealt.size == Rules.FANTASY_CARDS)
        val s = FlSolver(tables)
        val b = Board()
        s.solve(dealt, b)
        val dests = IntArray(dealt.size) { Actions.DISCARD }
        for (r in 0..2) for (c in b.row(r)) dests[dealt.indexOf(c)] = r
        return dests to s.lastValue
    }

    /** Value of a specific fantasyland arrangement under the solver's objective (NaN if it fouls). */
    fun fantasyValueOf(dests: IntArray): Float {
        val b = Board()
        for (i in dests.indices) if (dests[i] != Actions.DISCARD) b.add(dests[i], dealt[i])
        return FlSolver(tables).evaluate(b)
    }

    private fun finish() {
        val f = sim.finals()
        val pts = Scoring.score(f[0], f[1])
        val vals = arrayOf(intArrayOf(f[0].vTop, f[0].vMid, f[0].vBot), intArrayOf(f[1].vTop, f[1].vMid, f[1].vBot))
        fun roy(r: Int, v: Int) = when (r) { TOP -> Eval.royaltyTop(v); MID -> Eval.royaltyMiddle(v); else -> Eval.royaltyBottom(v) }
        val rows = Array(2) { p ->
            Array(3) { r ->
                val o = when {
                    f[p].foul && f[1 - p].foul -> 0
                    f[p].foul -> -1
                    f[1 - p].foul -> 1
                    else -> Integer.signum(vals[p][r] - vals[1 - p][r])
                }
                RowResult(vals[p][r], if (f[p].foul) 0 else roy(r, vals[p][r]), o)
            }
        }
        var scooped = -1
        for (p in 0..1) if (rows[p].all { it.outcome == 1 }) scooped = p
        fantasyNext[0] = f[0].fantasy; fantasyNext[1] = f[1].fantasy
        total += pts
        showdown = Showdown(
            booleanArrayOf(f[0].foul, f[1].foul), rows,
            intArrayOf(f[0].royalties, f[1].royalties), scooped, pts, fantasyNext.copyOf(),
        )
    }
}
