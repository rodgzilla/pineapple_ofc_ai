package ofc.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TailTest {
    /** The exact tail must equal a brute-force loop over every draw and every placement. */
    @Test
    fun matchesBruteForce() {
        val rng = Rng(77)
        val deck = IntArray(52) { it }
        val tail = TailSolver()
        repeat(60) { trial ->
            rng.shuffle(deck)
            val sim = Sim(null, 1)
            sim.reset()
            val last = trial % 2
            val other = 1 - last
            var pos = 0
            // the finished player: sorted so a good share of boards stand
            val oc = deck.copyOfRange(0, 13).let { if (trial % 3 == 0) it.toList() else it.sortedBy { c -> Cards.rank(c) } }
            for (i in 0 until 13) sim.place(other, if (i < 3) TOP else if (i < 8) MID else BOT, oc[i])
            pos = 13
            // the last mover: 11 cards, two open slots chosen at random
            val caps = intArrayOf(3, 5, 5)
            repeat(2) { while (true) { val r = rng.nextInt(3); if (caps[r] > 0) { caps[r]--; break } } }
            val mine = deck.copyOfRange(pos, pos + 11).sortedBy { c -> Cards.rank(c) }
            var q = 0
            for (r in 0..2) repeat(caps[r]) { sim.place(last, r, mine[q++]) }
            pos += 11
            val n = pos + 12 // a 12-card pool keeps the brute force quick
            var total = 0.0
            var count = 0
            val cards = IntArray(3)
            for (i in pos until n - 2) for (j in i + 1 until n - 1) for (k in j + 1 until n) {
                cards[0] = deck[i]; cards[1] = deck[j]; cards[2] = deck[k]
                val s = Sim(null, 1)
                s.copyFrom(sim)
                s.chooseFinalExact(last, cards, 0)
                total += s.result0()
                count++
            }
            assertEquals(total / count, tail.value(sim, last, deck, pos, n), 1e-4, "trial $trial")
        }
    }

    /** On the first player's last street the search is exact, and agrees with plain sampling. */
    @Test
    fun exactSearchAgreesWithSampling() {
        val rng = Rng(5)
        fun arr(n: Int, sc: Float) = FloatArray(n) { (rng.nextFloat() - 0.5f) * sc }
        val net = Net(Feat.COUNT, 16, 8, 8, arr(Feat.COUNT * 16, 0.5f), arr(16, 0.1f),
            arr(16 * 8, 0.5f), arr(8, 0.1f), arr(8 * 8, 0.5f), arr(8, 0.1f), arr(8, 0.5f), 0f)
        val exact = Searcher(net, RowTables.synthetic(), 2)
        val sampled = Searcher(net, RowTables.synthetic(), 2).apply { exactTail = false; maxCandidates = 27; priorMargin = 1000f; eliminationZ = 1e9 }
        val deck = IntArray(52) { it }
        repeat(3) {
            rng.shuffle(deck)
            val sim = Sim(net, 3)
            sim.reset()
            var pos = 0
            for (p in 0..1) {
                val cards = deck.copyOfRange(pos, pos + 11).sortedBy { c -> Cards.rank(c) }
                val rows = intArrayOf(TOP, TOP, MID, MID, MID, MID, BOT, BOT, BOT, BOT, if (p == 0) MID else TOP)
                for (i in 0 until 11) sim.place(p, rows[i], cards[i])
                pos += 11
            }
            val a = exact.search(sim, 0, deck, pos, 3, 60_000, 64)
            val b = sampled.search(sim, 0, deck, pos, 3, 60_000, 6000)
            assertTrue(a.exact)
            assertTrue(a.rollouts.all { it == 1 })
            for (i in a.actions.indices) {
                assertEquals(b.valueOf(a.actions[i]), a.values[i], 0.45f, "action ${a.actions[i]}")
            }
        }
        exact.shutdown(); sampled.shutdown()
    }

    @Test
    fun lastStreetPuzzlesAreExact() {
        val rng = Rng(9)
        fun arr(n: Int, sc: Float) = FloatArray(n) { (rng.nextFloat() - 0.5f) * sc }
        val net = Net(Feat.COUNT, 16, 8, 8, arr(Feat.COUNT * 16, 0.5f), arr(16, 0.1f),
            arr(16 * 8, 0.5f), arr(8, 0.1f), arr(8 * 8, 0.5f), arr(8, 0.1f), arr(8, 0.5f), 0f)
        val gen = PuzzleGenerator(net, RowTables.synthetic(), 2, 11)
        gen.lineSeeds = 16; gen.profileSeeds = 100; gen.obviousGap = 100f
        gen.streets = intArrayOf(5)
        repeat(3) {
            val p = gen.next()!!
            assertEquals(5, p.street)
            assertTrue(p.exact && p.heroFirst)
            assertTrue(p.gap >= gen.exactClearMargin)
            // every legal move was valued, none left to the network's guess
            assertTrue(p.rollouts.all { it == 1 })
            assertEquals(4, gen.explain(p, p.actions.last()).plan.size)
        }
        gen.shutdown()
    }
}
