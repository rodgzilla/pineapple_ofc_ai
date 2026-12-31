package ofc.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExplainTest {
    private fun board(top: String, mid: String, bot: String) = Board().also { b ->
        Cards.parseAll(top).forEach { b.add(TOP, it) }
        Cards.parseAll(mid).forEach { b.add(MID, it) }
        Cards.parseAll(bot).forEach { b.add(BOT, it) }
    }

    private fun fin(b: Board) = Final().also { it.set(b, false) }

    @Test
    fun componentsAddUpToTheScore() {
        // Random complete boards: the profile's components must reproduce the real result.
        val rng = Rng(8)
        val deck = IntArray(52) { it }
        val prof = Profile()
        var total = 0.0
        repeat(5000) {
            rng.shuffle(deck)
            val a = Board(); val b = Board()
            // sort so that a fair share of boards do not foul
            val ca = deck.copyOfRange(0, 13).sortedBy { Cards.rank(it) }
            val cb = deck.copyOfRange(13, 26).let { if (it[0] % 2 == 0) it.sortedBy { c -> Cards.rank(c) } else it.toList() }
            for (i in 0 until 13) { a.add(if (i < 3) TOP else if (i < 8) MID else BOT, ca[i]); b.add(if (i < 3) TOP else if (i < 8) MID else BOT, cb[i]) }
            val fa = fin(a); val fb = fin(b)
            prof.add(fa, fb)
            total += Scoring.score(fa, fb) + Rules.fantasyValue * ((if (fa.fantasy) 1 else 0) - (if (fb.fantasy) 1 else 0))
        }
        assertEquals(total / 5000, prof.value, 1e-6)
        assertTrue(prof.foul in 1 until 5000, "test should cover fouled and clean hands")
    }

    @Test
    fun explainsTheBiggestDifferenceFirst() {
        val opp = fin(board("Kh 8d 2c", "9h 9d 5h 6c 8c", "Th Td 4c 3h 3d"))
        // best: queens on top and a flush below; other: same hand fouled half the time
        val good = fin(board("Qs Qd 2h", "Ks Kd 4s 4d 9h", "As 3s 5s 7s 9s"))
        val bad = fin(board("As Ad 2h", "Ks Kd 4s 4d 9h", "Qs 3s 5s 7s 9d"))
        val best = Profile(); val other = Profile()
        repeat(100) { best.add(good, opp); other.add(if (it % 2 == 0) good else bad, opp) }
        val e = Explainer.explain(best, other, otherIsYours = true)
        assertEquals(4, e.plan.size)
        assertTrue(e.plan[0].contains("fantasyland"), e.plan[0])
        assertTrue(e.plan[2].contains("flush"), e.plan[2])
        assertTrue(e.reasons.any { it.startsWith("Fouls less often (0% vs 50%)") }, e.reasons.toString())
        assertTrue(e.reasons.any { it.startsWith("Fantasyland more often (100% vs 50% for yours)") }, e.reasons.toString())
        assertEquals("Fouls", e.table[1].first)
        assertEquals("50%", e.table[1].third)
    }

    @Test
    fun explainsEveryMoveOfRealPuzzlesWithoutFailing() {
        val rng = Rng(21)
        fun arr(n: Int, sc: Float) = FloatArray(n) { (rng.nextFloat() - 0.5f) * sc }
        val net = Net(Feat.COUNT, 16, 8, 8, arr(Feat.COUNT * 16, 0.5f), arr(16, 0.1f),
            arr(16 * 8, 0.5f), arr(8, 0.1f), arr(8 * 8, 0.5f), arr(8, 0.1f), arr(8, 0.5f), 0f)
        val gen = PuzzleGenerator(net, RowTables.synthetic(), 2, 4)
        gen.deepSeeds = 300; gen.lineSeeds = 16; gen.profileSeeds = 100
        gen.clearMargin = 0.2f; gen.obviousGap = 100f
        repeat(4) {
            val p = gen.next()!!
            for (a in p.actions) {
                val e = gen.explain(p, a)
                assertEquals(4, e.plan.size)
                assertTrue(e.reasons.isNotEmpty())
            }
        }
        gen.shutdown()
    }
}
