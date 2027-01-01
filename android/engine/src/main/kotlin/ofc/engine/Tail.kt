package ofc.engine

/**
 * Exact end of a hand. When one player is finished and the other has only
 * the last street left (three cards, two open slots), the result no longer
 * needs sampling: this averages over every possible three-card draw, with
 * the last mover placing each draw in the way that is best for them.
 */
class TailSolver {
    private val opp = Final()
    private val cur = IntArray(3)
    private val vA = IntArray(52); private val rA = IntArray(52)
    private val vB = IntArray(52); private val rB = IntArray(52)
    private val pairV = IntArray(52 * 52); private val pairR = IntArray(52 * 52)
    private val rowCards = IntArray(5)

    private var oppFoul = false
    private var oppRoy = 0
    private var oppFl = 0f
    private var oppTop = 0; private var oppMid = 0; private var oppBot = 0
    private var inFantasy = false

    /**
     * Expected result for player 0 when [last] (two open slots) draws three
     * cards at random from `deck[from until n]` and sets them optimally.
     */
    fun value(sim: Sim, last: Int, deck: IntArray, from: Int, n: Int): Double {
        val me = sim.boards[last]
        val other = 1 - last
        opp.set(sim.boards[other], sim.hidden[other])
        oppFoul = opp.foul; oppRoy = opp.royalties
        oppFl = if (opp.fantasy) Rules.fantasyValue else 0f
        oppTop = opp.vTop; oppMid = opp.vMid; oppBot = opp.vBot
        inFantasy = sim.hidden[last]

        var ra = -1; var rb = -1
        for (r in 0..2) {
            val f = me.free(r)
            if (f == 2) { ra = r; rb = r } else if (f == 1) { if (ra < 0) ra = r else rb = r }
        }
        check(ra >= 0 && rb >= 0 && me.count() == 11) { "tail needs exactly two open slots" }
        var fixedRoy = 0
        for (r in 0..2) if (me.free(r) == 0) {
            val v = rowValue(me, r, -1, -1)
            cur[r] = v
            fixedRoy += royalty(r, v)
        }
        val m = n - from
        var total = 0.0
        if (ra != rb) {
            for (i in 0 until m) {
                val c = deck[from + i]
                vA[i] = rowValue(me, ra, c, -1); rA[i] = royalty(ra, vA[i])
                vB[i] = rowValue(me, rb, c, -1); rB[i] = royalty(rb, vB[i])
            }
            for (i in 0 until m - 2) for (j in i + 1 until m - 1) for (k in j + 1 until m) {
                var best = option(ra, rb, i, j, fixedRoy)
                var s = option(ra, rb, j, i, fixedRoy); if (s > best) best = s
                s = option(ra, rb, i, k, fixedRoy); if (s > best) best = s
                s = option(ra, rb, k, i, fixedRoy); if (s > best) best = s
                s = option(ra, rb, j, k, fixedRoy); if (s > best) best = s
                s = option(ra, rb, k, j, fixedRoy); if (s > best) best = s
                total += best
            }
        } else {
            for (i in 0 until m - 1) for (j in i + 1 until m) {
                val v = rowValue(me, ra, deck[from + i], deck[from + j])
                pairV[i * 52 + j] = v; pairR[i * 52 + j] = royalty(ra, v)
            }
            for (i in 0 until m - 2) for (j in i + 1 until m - 1) for (k in j + 1 until m) {
                var best = pairOption(ra, i * 52 + j, fixedRoy)
                var s = pairOption(ra, i * 52 + k, fixedRoy); if (s > best) best = s
                s = pairOption(ra, j * 52 + k, fixedRoy); if (s > best) best = s
                total += best
            }
        }
        val combos = m.toLong() * (m - 1) * (m - 2) / 6
        val avg = total / combos
        return if (last == 0) avg else -avg
    }

    private fun option(ra: Int, rb: Int, x: Int, y: Int, fixedRoy: Int): Float {
        cur[ra] = vA[x]; cur[rb] = vB[y]
        return score(cur[0], cur[1], cur[2], fixedRoy + rA[x] + rB[y])
    }

    private fun pairOption(r: Int, idx: Int, fixedRoy: Int): Float {
        cur[r] = pairV[idx]
        return score(cur[0], cur[1], cur[2], fixedRoy + pairR[idx])
    }

    /** Result for the last mover with final rows (vt, vm, vb) and [roy] royalties if the hand stands. */
    private fun score(vt: Int, vm: Int, vb: Int, roy: Int): Float {
        if (vt > vm || vm > vb) return (if (oppFoul) 0f else -6f - oppRoy) - oppFl
        val s = if (oppFoul) {
            6 + roy
        } else {
            var w = Integer.signum(vt - oppTop) + Integer.signum(vm - oppMid) + Integer.signum(vb - oppBot)
            if (w == 3) w = 6 else if (w == -3) w = -6
            w + roy - oppRoy
        }
        val fl = if (inFantasy) Eval.staysInFantasy(vt, vb) else Eval.topEntersFantasy(vt)
        return s + (if (fl) Rules.fantasyValue else 0f) - oppFl
    }

    private fun royalty(r: Int, v: Int) = when (r) {
        TOP -> Eval.royaltyTop(v)
        MID -> Eval.royaltyMiddle(v)
        else -> Eval.royaltyBottom(v)
    }

    /** Value of row [r] of [b] once [x] (and [y]) are added to it; -1 = nothing to add. */
    private fun rowValue(b: Board, r: Int, x: Int, y: Int): Int {
        val o = Board.OFF[r]
        var k = b.n[r]
        for (i in 0 until k) rowCards[i] = b.c[o + i]
        if (x >= 0) rowCards[k++] = x
        if (y >= 0) rowCards[k++] = y
        return if (r == TOP) Eval.eval3(rowCards[0], rowCards[1], rowCards[2])
        else Eval.eval5(rowCards[0], rowCards[1], rowCards[2], rowCards[3], rowCards[4])
    }
}
