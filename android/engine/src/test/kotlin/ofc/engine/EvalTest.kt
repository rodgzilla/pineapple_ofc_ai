package ofc.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvalTest {
    private fun e5(s: String): Int { val c = Cards.parseAll(s); return Eval.eval5(c[0], c[1], c[2], c[3], c[4]) }
    private fun e3(s: String): Int { val c = Cards.parseAll(s); return Eval.eval3(c[0], c[1], c[2]) }

    /** Slow, obviously-correct reference evaluator. */
    private fun ref(cards: IntArray): Int {
        val ranks = cards.map { Cards.rank(it) + 1 }
        val groups = ranks.groupBy { it }.map { it.value.size to it.key }
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.first }.thenByDescending { it.second })
        val shape = groups.map { it.first }
        val order = groups.map { it.second }
        val flush = cards.size == 5 && cards.map { Cards.suit(it) }.distinct().size == 1
        val distinct = ranks.sortedDescending()
        var straightHi = 0
        if (cards.size == 5 && shape.size == 5) {
            if (distinct[0] - distinct[4] == 4) straightHi = distinct[0]
            else if (distinct == listOf(13, 4, 3, 2, 1)) straightHi = 4
        }
        val cat = when {
            straightHi > 0 && flush -> 8
            shape == listOf(4, 1) -> 7
            shape == listOf(3, 2) -> 6
            flush -> 5
            straightHi > 0 -> 4
            shape[0] == 3 -> 3
            shape.take(2) == listOf(2, 2) -> 2
            shape[0] == 2 -> 1
            else -> 0
        }
        val tb = if (straightHi > 0) listOf(straightHi) else order
        var v = cat shl 20
        for (i in tb.indices) v = v or (tb[i] shl (16 - 4 * i))
        return v
    }

    @Test
    fun matchesReferenceOnRandomHands() {
        val rng = Rng(42)
        val deck = IntArray(52) { it }
        repeat(300_000) {
            rng.shuffle(deck)
            assertEquals(ref(deck.copyOf(5)), Eval.eval5(deck[0], deck[1], deck[2], deck[3], deck[4]))
            assertEquals(ref(deck.copyOfRange(5, 8)), Eval.eval3(deck[5], deck[6], deck[7]))
        }
    }

    @Test
    fun categoriesAndOrdering() {
        assertEquals(Eval.STRAIGHT_FLUSH, Eval.category(e5("As Ks Qs Js Ts")))
        assertEquals(Eval.STRAIGHT, Eval.category(e5("As 2d 3s 4c 5h")))
        assertTrue(e5("2s 3d 4s 5c 6h") > e5("As 2d 3s 4c 5h"))
        assertTrue(e5("Ks Kd 2s 2c 3h") > e5("Qs Qd Js Jc Ah"))
        assertTrue(e5("As Ad Ks 3c 2h") > e3("As Ad Ks"), "middle AAK32 must not foul under top AAK")
        assertTrue(e5("As Kd Qs 3c 2h") > e3("Ah Kh Qh"))
        assertTrue(e3("2s 2d 2h") > e5("As Ad Ks Kc Qh"))
        assertTrue(e5("2s 2d 2h 4c 3s") > e3("As Ad Ks"))
    }

    @Test
    fun royalties() {
        assertEquals(0, Eval.royaltyTop(e3("5s 5d Ah")))
        assertEquals(1, Eval.royaltyTop(e3("6s 6d Ah")))
        assertEquals(7, Eval.royaltyTop(e3("Qs Qd 2h")))
        assertEquals(9, Eval.royaltyTop(e3("As Ad 2h")))
        assertEquals(10, Eval.royaltyTop(e3("2s 2d 2h")))
        assertEquals(22, Eval.royaltyTop(e3("As Ad Ah")))
        assertEquals(2, Eval.royaltyMiddle(e5("7s 7d 7h 2c 3d")))
        assertEquals(4, Eval.royaltyMiddle(e5("As 2d 3s 4c 5h")))
        assertEquals(8, Eval.royaltyMiddle(e5("As 2s 3s 4s 9s")))
        assertEquals(12, Eval.royaltyMiddle(e5("As Ad 3s 3c 3h")))
        assertEquals(20, Eval.royaltyMiddle(e5("As 3d 3s 3c 3h")))
        assertEquals(30, Eval.royaltyMiddle(e5("As 2s 3s 4s 5s")))
        assertEquals(50, Eval.royaltyMiddle(e5("As Ks Qs Js Ts")))
        assertEquals(0, Eval.royaltyBottom(e5("7s 7d 7h 2c 3d")))
        assertEquals(2, Eval.royaltyBottom(e5("As 2d 3s 4c 5h")))
        assertEquals(4, Eval.royaltyBottom(e5("As 2s 3s 4s 9s")))
        assertEquals(6, Eval.royaltyBottom(e5("As Ad 3s 3c 3h")))
        assertEquals(10, Eval.royaltyBottom(e5("As 3d 3s 3c 3h")))
        assertEquals(15, Eval.royaltyBottom(e5("9s Ks Qs Js Ts")))
        assertEquals(25, Eval.royaltyBottom(e5("As Ks Qs Js Ts")))
    }

    private fun board(top: String, mid: String, bot: String): Board {
        val b = Board()
        Cards.parseAll(top).forEach { b.add(TOP, it) }
        Cards.parseAll(mid).forEach { b.add(MID, it) }
        Cards.parseAll(bot).forEach { b.add(BOT, it) }
        return b
    }

    private fun fin(b: Board, fl: Boolean = false) = Final().also { it.set(b, fl) }

    @Test
    fun scoring() {
        val a = fin(board("Qs Qd 2h", "Ks Kd 4s 4c 9h", "As 3s 5s 7s 9s"))
        assertFalse(a.foul); assertTrue(a.fantasy); assertEquals(7 + 4, a.royalties)
        val b = fin(board("Kh 8d 2c", "Ah Ad 5h 6c 8c", "Th Td Tc 3h 3d"))
        assertFalse(b.foul); assertFalse(b.fantasy); assertEquals(6, b.royalties)
        // a wins top and middle (two pair beats aces), b wins the bottom
        assertEquals(1 + 11 - 6, Scoring.score(a, b))
        assertEquals(-1 - 11 + 6, Scoring.score(b, a))
        val foul = fin(board("As Ad 2h", "Ks Kd 4s 4c 9h", "Qs 3s 5s 7s 9d"))
        assertTrue(foul.foul); assertFalse(foul.fantasy)
        assertEquals(6 + 6, Scoring.score(b, foul))
        assertEquals(0, Scoring.score(foul, foul))
        val scoop = fin(board("Ac Kc 3c", "Ah Ad 5h 6c 8c", "Jh Jd Jc Js 3d"))
        val weak = fin(board("9h 8d 2c", "Qh Qc 5d 6d 8h", "Th Td Tc 3h 2d"))
        assertEquals(6 + 10, Scoring.score(scoop, weak))
        // staying in fantasyland needs trips on top or quads on the bottom
        assertTrue(fin(scoop.let { board("Ac Kc 3c", "Ah Ad 5h 6c 8c", "Jh Jd Jc Js 3d") }, true).fantasy)
        assertFalse(fin(board("Qs Qd 2h", "Ks Kd 4s 4c 9h", "As 3s 5s 7s 9s"), true).fantasy)
    }

    @Test
    fun actionTables() {
        assertEquals(232, Actions.INITIAL.size)
        assertEquals(27, Actions.STREET.size)
        val b = Board()
        assertEquals(232, Actions.INITIAL.count { Actions.isLegal(it, b) })
        repeat(5) { b.add(MID, it) }
        b.add(TOP, 10); b.add(TOP, 11)
        // one top slot and the bottom left: discard x (top|bot, top|bot) minus two on top
        assertEquals(3 * 3, Actions.STREET.count { Actions.isLegal(it, b) })
    }

    @Test
    fun fantasySolverFindsObviousHands() {
        val solver = FlSolver(RowTables.synthetic())
        val out = Board()
        val hand = Cards.parseAll("As Ks Qs Js Ts Ah Ad Ac 9h 9d 9c 2s 2d 7c")
        val disc = solver.solve(hand, out)
        val f = fin(out, true)
        assertFalse(f.foul)
        assertEquals(25, Eval.royaltyBottom(f.vBot))
        assertTrue(f.royalties >= 25 + 12, "royal + full house at least, got ${f.royalties}: $out")
        assertTrue(disc in hand && disc !in out.c)
        assertEquals(13, (out.c.toSet()).size)
        // random hands: never foul, uses 13 distinct cards of the 14
        val rng = Rng(3)
        val deck = IntArray(52) { it }
        repeat(50) {
            rng.shuffle(deck)
            val h = deck.copyOf(14)
            val d = solver.solve(h, out)
            assertFalse(fin(out, true).foul)
            assertEquals(h.toSet(), out.c.toSet() + d)
        }
    }
}
