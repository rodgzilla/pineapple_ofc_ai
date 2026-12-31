package ofc.engine

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Empirical distribution of a normally playing opponent's final rows, used by
 * the fantasyland solver to estimate how often a given row wins.
 */
class RowTables(val foulProb: Float, val rows: Array<IntArray>) {

    /** P(my row with value [v] beats the opponent's row | opponent did not foul). */
    fun winProb(row: Int, v: Int): Float {
        val a = rows[row]
        val lo = lowerBound(a, v)
        val hi = lowerBound(a, v + 1)
        return (lo + 0.5f * (hi - lo)) / a.size
    }

    private fun lowerBound(a: IntArray, v: Int): Int {
        var lo = 0; var hi = a.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (a[m] < v) lo = m + 1 else hi = m
        }
        return lo
    }

    fun toBytes(): ByteArray {
        val bb = ByteBuffer.allocate(4 + 3 * 4 + 4 * rows.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        bb.putFloat(foulProb)
        for (r in rows) { bb.putInt(r.size); for (v in r) bb.putInt(v) }
        return bb.array()
    }

    companion object {
        fun load(input: InputStream): RowTables {
            val bb = ByteBuffer.wrap(input.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val fp = bb.float
            val rows = Array(3) { IntArray(bb.int).also { a -> for (i in a.indices) a[i] = bb.int } }
            return RowTables(fp, rows)
        }

        /** Crude fallback: opponent rows are random hands. Used only to bootstrap training. */
        fun synthetic(seed: Long = 1): RowTables {
            val rng = Rng(seed)
            val deck = IntArray(52) { it }
            val n = 4000
            val rows = Array(3) { IntArray(n) }
            for (i in 0 until n) {
                rng.shuffle(deck)
                rows[0][i] = Eval.eval3(deck[0], deck[1], deck[2])
                val a = Eval.eval5(deck[3], deck[4], deck[5], deck[6], deck[7])
                val b = Eval.eval5(deck[8], deck[9], deck[10], deck[11], deck[12])
                rows[1][i] = minOf(a, b); rows[2][i] = maxOf(a, b)
            }
            for (r in rows) r.sort()
            return RowTables(0.3f, rows)
        }
    }
}
