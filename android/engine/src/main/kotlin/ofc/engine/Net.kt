package ofc.engine

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Value network. Input is a sparse binary feature vector describing the
 * position from one player's point of view just after that player placed
 * cards; output is that player's expected result for the hand in points
 * (including the value of fantasyland).
 *
 * The first layer is kept as an incrementally updated accumulator (a sum of
 * feature columns), the same trick chess engines use: evaluating a candidate
 * move only costs adding a few columns plus two tiny dense layers.
 */
class Net(
    val nf: Int, val h1: Int, val h2: Int, val h3: Int,
    val w1: FloatArray, val b1: FloatArray,   // [nf][h1]
    val w2: FloatArray, val b2: FloatArray,   // [h1][h2]
    val w3: FloatArray, val b3: FloatArray,   // [h2][h3]
    val w4: FloatArray, val b4: Float,        // [h3]
) {
    class Scratch(net: Net) {
        val x1 = FloatArray(net.h1)
        val idx = IntArray(net.h1 + 1)
        val x2 = FloatArray(net.h2)
        val x3 = FloatArray(net.h3)
    }

    fun initAcc(acc: FloatArray) = System.arraycopy(b1, 0, acc, 0, h1)

    fun add(acc: FloatArray, f: Int) {
        val o = f * h1
        for (i in 0 until h1) acc[i] += w1[o + i]
    }

    fun sub(acc: FloatArray, f: Int) {
        val o = f * h1
        for (i in 0 until h1) acc[i] -= w1[o + i]
    }

    /** Value of the position `acc + feats[0 until nFeats]`, in points. */
    fun eval(acc: FloatArray, feats: IntArray, nFeats: Int, s: Scratch): Float {
        val x1 = s.x1
        val w1 = w1
        val h1 = h1
        // First layer: one fused pass for the common move sizes (3 or 5 cards).
        when (nFeats) {
            3 -> {
                val o0 = feats[0] * h1; val o1 = feats[1] * h1; val o2 = feats[2] * h1
                for (i in 0 until h1) x1[i] = acc[i] + w1[o0 + i] + w1[o1 + i] + w1[o2 + i]
            }
            5 -> {
                val o0 = feats[0] * h1; val o1 = feats[1] * h1; val o2 = feats[2] * h1
                val o3 = feats[3] * h1; val o4 = feats[4] * h1
                for (i in 0 until h1) x1[i] = acc[i] + w1[o0 + i] + w1[o1 + i] + w1[o2 + i] + w1[o3 + i] + w1[o4 + i]
            }
            else -> {
                System.arraycopy(acc, 0, x1, 0, h1)
                for (k in 0 until nFeats) {
                    val o = feats[k] * h1
                    for (i in 0 until h1) x1[i] += w1[o + i]
                }
            }
        }
        // Collect the active units (branch-free), then accumulate them four at a
        // time: short dependency chains run well even without SIMD.
        val idx = s.idx
        var na = 0
        for (i in 0 until h1) {
            idx[na] = i
            na += if (x1[i] > 0f) 1 else 0
        }
        val x2 = s.x2
        val w2 = w2
        val h2 = h2
        System.arraycopy(b2, 0, x2, 0, h2)
        var a = 0
        while (a + 4 <= na) {
            val i0 = idx[a]; val i1 = idx[a + 1]; val i2 = idx[a + 2]; val i3 = idx[a + 3]
            val v0 = x1[i0]; val v1 = x1[i1]; val v2 = x1[i2]; val v3 = x1[i3]
            val o0 = i0 * h2; val o1 = i1 * h2; val o2 = i2 * h2; val o3 = i3 * h2
            for (j in 0 until h2) {
                x2[j] += (v0 * w2[o0 + j] + v1 * w2[o1 + j]) + (v2 * w2[o2 + j] + v3 * w2[o3 + j])
            }
            a += 4
        }
        while (a < na) {
            val i = idx[a]
            val x = x1[i]
            val o = i * h2
            for (j in 0 until h2) x2[j] += x * w2[o + j]
            a++
        }
        val x3 = s.x3
        System.arraycopy(b3, 0, x3, 0, h3)
        for (i in 0 until h2) {
            val x = x2[i]
            if (x > 0f) {
                val o = i * h3
                for (j in 0 until h3) x3[j] += x * w3[o + j]
            }
        }
        var out = b4
        for (i in 0 until h3) {
            val x = x3[i]
            if (x > 0f) out += x * w4[i]
        }
        return out * OUT_SCALE
    }

    companion object {
        const val MAGIC = 0x4F464331 // "OFC1"
        const val OUT_SCALE = 10f

        fun load(input: InputStream): Net {
            val bytes = input.readBytes()
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(bb.int == MAGIC) { "bad net file" }
            val nf = bb.int; val h1 = bb.int; val h2 = bb.int; val h3 = bb.int
            fun arr(n: Int) = FloatArray(n).also { bb.asFloatBuffer().get(it); bb.position(bb.position() + 4 * n) }
            val w1 = arr(nf * h1); val b1 = arr(h1)
            val w2 = arr(h1 * h2); val b2 = arr(h2)
            val w3 = arr(h2 * h3); val b3 = arr(h3)
            val w4 = arr(h3); val b4 = bb.float
            return Net(nf, h1, h2, h3, w1, b1, w2, b2, w3, b3, w4, b4)
        }
    }
}

/** Feature indexing shared by the engine and the training pipeline. */
object Feat {
    const val MY_ROW = 0          // planes 0..2: my top/mid/bot
    const val MY_DISCARD = 3      // plane 3
    const val OPP_ROW = 4         // planes 4..6
    const val OPP_FANTASY = 364   // opponent is in fantasyland (board hidden)
    const val COUNT = 368

    fun my(row: Int, card: Int) = row * 52 + card
    fun discard(card: Int) = 3 * 52 + card
    fun opp(row: Int, card: Int) = (4 + row) * 52 + card
}
