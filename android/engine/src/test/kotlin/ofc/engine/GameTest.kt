package ofc.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GameTest {
    private fun randomNet(seed: Long): Net {
        val rng = Rng(seed)
        fun arr(n: Int, s: Float) = FloatArray(n) { (rng.nextFloat() - 0.5f) * s }
        val h1 = 16; val h2 = 8; val h3 = 8
        return Net(Feat.COUNT, h1, h2, h3, arr(Feat.COUNT * h1, 0.5f), arr(h1, 0.1f),
            arr(h1 * h2, 0.5f), arr(h2, 0.1f), arr(h2 * h3, 0.5f), arr(h3, 0.1f), arr(h3, 0.5f), 0f)
    }

    private fun randomHumanMove(g: Game, rng: Rng) {
        val k = g.dealt.size
        while (true) {
            val dests = IntArray(k) { rng.nextInt(3) }
            if (k != 5) dests[rng.nextInt(k)] = Actions.DISCARD
            if (g.checkHuman(dests) == null) { g.humanMove(dests); return }
        }
    }

    @Test
    fun playsWholeMatchesIncludingFantasyland() {
        val net = randomNet(1)
        val tables = RowTables.synthetic()
        val searcher = Searcher(net, tables, 2)
        val g = Game(net, tables, 11)
        val rng = Rng(5)
        var total = 0
        var sawHumanFl = false; var sawAiFl = false
        repeat(40) { hand ->
            // force fantasyland regularly so every flow is exercised
            g.restore(hand, total, humanFantasy = hand % 4 == 1 || hand % 4 == 3, aiFantasy = hand % 4 >= 2)
            g.startHand()
            sawHumanFl = sawHumanFl || g.fantasy[0]; sawAiFl = sawAiFl || g.fantasy[1]
            var guard = 0
            while (!g.handOver) {
                assertTrue(guard++ < 20)
                if (g.toAct == Game.HUMAN) {
                    assertEquals(if (g.fantasy[0]) 14 else if (g.street == 1) 5 else 3, g.dealt.size)
                    randomHumanMove(g, rng)
                } else {
                    g.aiMove(searcher, 5)
                }
            }
            val sd = assertNotNull(g.showdown)
            for (p in 0..1) {
                val cards = g.sim.boards[p].c
                assertTrue(cards.all { it >= 0 })
            }
            // no card appears twice across both boards
            val all = g.sim.boards[0].c.toList() + g.sim.boards[1].c.toList()
            assertEquals(26, all.toSet().size)
            total += sd.points
            assertEquals(total, g.total)
            // zero-sum row outcomes
            for (r in 0..2) assertEquals(0, sd.rows[0][r].outcome + sd.rows[1][r].outcome)
        }
        assertTrue(sawHumanFl && sawAiFl)
        searcher.shutdown()
    }

    @Test
    fun rejectsIllegalHumanMoves() {
        val net = randomNet(2)
        val g = Game(net, RowTables.synthetic(), 3)
        g.restore(0, 0, false, false)
        g.startHand() // hand 1: human first
        assertEquals(Game.HUMAN, g.toAct)
        assertNotNull(g.checkHuman(intArrayOf(0, 0, 0, 0, 1)), "four cards on top")
        assertNotNull(g.checkHuman(intArrayOf(0, 1, 2, 3, 1)), "discard on first street")
        assertNotNull(g.checkHuman(intArrayOf(0, 1, 2)), "wrong card count")
        assertNull(g.checkHuman(intArrayOf(0, 1, 2, 2, 1)))
    }

    @Test
    fun searchDoesNotSeeHiddenInformation() {
        // Two games identical in what the AI can see but differing in the human's
        // fantasyland hand and discards must produce identical network priors.
        val net = randomNet(4)
        val tables = RowTables.synthetic()
        val a = Sim(net, 1); val b = Sim(net, 1)
        a.reset(true, false); b.reset(true, false)
        val ba = Board(); val bb = Board()
        for (i in 0 until 13) { ba.add(if (i < 3) 0 else if (i < 8) 1 else 2, i); bb.add(if (i < 3) 0 else if (i < 8) 1 else 2, 20 + i) }
        a.setFantasyBoard(0, ba); b.setFantasyBoard(0, bb)
        val cards = intArrayOf(40, 41, 42, 43, 44)
        val va = Sim(net, 2); val vb = Sim(net, 2)
        va.copyViewFrom(a, 1); vb.copyViewFrom(b, 1)
        va.evaluate(1, cards, 0, 5); vb.evaluate(1, cards, 0, 5)
        assertEquals(va.nActs, vb.nActs)
        for (i in 0 until va.nActs) assertEquals(va.vals[i], vb.vals[i])
        assertTrue(va.boards[0].count() == 0, "hidden board must not be copied into the view")
    }
}
