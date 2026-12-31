package ofc.engine

/**
 * Sets a 14-card fantasyland hand: exhaustive search over every legal
 * arrangement, maximising royalties + the value of staying in fantasyland +
 * expected row points against a normally playing opponent.
 */
class FlSolver(private val tables: RowTables) {
    private val n = Rules.FANTASY_CARDS
    private val full = (1 shl n) - 1
    private val c5 = combos(n, 5)
    private val c3 = combos(n, 3)
    private val order = IntArray(c5.size)
    private val sMask = IntArray(c5.size)
    private val sVal = IntArray(c5.size)
    private val sMidRoy = FloatArray(c5.size)
    private val sMidP = FloatArray(c5.size)
    private val sBotRoy = FloatArray(c5.size)
    private val sBotP = FloatArray(c5.size)
    private val topVal = IntArray(1 shl n)
    private val topRoy = FloatArray(1 shl n)
    private val topP = FloatArray(1 shl n)
    private val keys = LongArray(c5.size)
    private val cs = IntArray(5)

    /** Best expected value found by the last [solve]. */
    var lastValue = 0f

    /** Writes the best arrangement of [cards] (14 of them) to [out]; returns the discarded card. */
    fun solve(cards: IntArray, out: Board): Int {
        val fv = Rules.fantasyValue
        for (i in c5.indices) {
            val m = c5[i]
            var k = 0
            var mm = m
            while (mm != 0) { cs[k++] = cards[Integer.numberOfTrailingZeros(mm)]; mm = mm and (mm - 1) }
            val v = Eval.eval5(cs[0], cs[1], cs[2], cs[3], cs[4])
            keys[i] = (v.toLong() shl 32) or m.toLong()
        }
        keys.sort()
        val nc = c5.size
        for (i in 0 until nc) {
            val key = keys[nc - 1 - i]
            val v = (key ushr 32).toInt()
            sMask[i] = key.toInt()
            sVal[i] = v
            sMidRoy[i] = Eval.royaltyMiddle(v).toFloat()
            sMidP[i] = tables.winProb(MID, v)
            sBotRoy[i] = Eval.royaltyBottom(v) + (if (Eval.category(v) >= Eval.QUADS) fv else 0f)
            sBotP[i] = tables.winProb(BOT, v)
        }
        for (m in c3) {
            val a = Integer.numberOfTrailingZeros(m)
            val m2 = m and (m - 1)
            val b = Integer.numberOfTrailingZeros(m2)
            val c = Integer.numberOfTrailingZeros(m2 and (m2 - 1))
            val v = Eval.eval3(cards[a], cards[b], cards[c])
            topVal[m] = v
            topRoy[m] = Eval.royaltyTop(v) + (if (Eval.category(v) == Eval.TRIPS) fv else 0f)
            topP[m] = tables.winProb(TOP, v)
        }
        val pf = tables.foulProb
        val nf = 1f - pf
        var best = Float.NEGATIVE_INFINITY
        var bb = 0; var bm = 0; var bt = 0
        for (i in 0 until nc) {
            val mi = sMask[i]
            val pb = sBotP[i]
            val rb = sBotRoy[i]
            for (j in i + 1 until nc) {
                val mj = sMask[j]
                if (mi and mj != 0) continue
                val vm = sVal[j]
                val pm = sMidP[j]
                val base = rb + sMidRoy[j] + pf * 6f
                var rem = full and (mi or mj).inv()
                val rem0 = rem
                while (rem != 0) {
                    val bit = rem and -rem
                    rem = rem xor bit
                    val tm = rem0 xor bit
                    if (topVal[tm] > vm) continue
                    val pt = topP[tm]
                    val ev = base + topRoy[tm] + nf * (2f * (pt + pm + pb) - 3f +
                        3f * (pt * pm * pb - (1f - pt) * (1f - pm) * (1f - pb)))
                    if (ev > best) { best = ev; bb = mi; bm = mj; bt = tm }
                }
            }
        }
        lastValue = best
        out.clear()
        var disc = -1
        for (i in 0 until n) {
            val bit = 1 shl i
            when {
                bt and bit != 0 -> out.add(TOP, cards[i])
                bm and bit != 0 -> out.add(MID, cards[i])
                bb and bit != 0 -> out.add(BOT, cards[i])
                else -> disc = cards[i]
            }
        }
        return disc
    }

    /** Value of a complete arrangement under the same objective as [solve]; NaN if it fouls. */
    fun evaluate(b: Board): Float {
        val f = Final()
        f.set(b, true)
        if (f.foul) return Float.NaN
        val fv = Rules.fantasyValue
        val pf = tables.foulProb
        val pt = tables.winProb(TOP, f.vTop)
        val pm = tables.winProb(MID, f.vMid)
        val pb = tables.winProb(BOT, f.vBot)
        return f.royalties + (if (f.fantasy) fv else 0f) + pf * 6f + (1f - pf) * (2f * (pt + pm + pb) - 3f +
            3f * (pt * pm * pb - (1f - pt) * (1f - pm) * (1f - pb)))
    }

    companion object {
        private fun combos(n: Int, k: Int): IntArray {
            val out = ArrayList<Int>()
            for (m in 0 until (1 shl n)) if (Integer.bitCount(m) == k) out.add(m)
            return out.toIntArray()
        }
    }
}
