package ofc.engine

/**
 * A move assigns each dealt card a destination: 2 bits per card, 0..2 = row,
 * 3 = discard. The first street places all five cards; later streets place
 * two of three and discard one.
 */
object Actions {
    const val DISCARD = 3

    fun dest(action: Int, i: Int) = (action shr (2 * i)) and 3

    /** All 232 first-street assignments (at most three cards on top). */
    val INITIAL: IntArray
    /** All 27 later-street assignments. */
    val STREET: IntArray
    /** Number of cards each action puts in each row, packed 4 bits per row. */
    private val need = IntArray(1 shl 10)

    init {
        val init = ArrayList<Int>()
        for (code in 0 until 243) {
            var x = code; var a = 0; var top = 0
            for (i in 0 until 5) {
                val r = x % 3; x /= 3
                a = a or (r shl (2 * i))
                if (r == TOP) top++
            }
            if (top <= 3) init.add(a)
        }
        INITIAL = init.toIntArray()
        val st = ArrayList<Int>()
        for (d in 0 until 3) for (ra in 0 until 3) for (rb in 0 until 3) {
            var a = DISCARD shl (2 * d)
            val i0 = if (d == 0) 1 else 0
            val i1 = if (d == 2) 1 else 2
            a = a or (ra shl (2 * i0)) or (rb shl (2 * i1))
            st.add(a)
        }
        STREET = st.toIntArray()
        for (a in INITIAL) need[a] = needOf(a, 5)
        for (a in STREET) need[a] = needOf(a, 3)
    }

    private fun needOf(a: Int, k: Int): Int {
        var n = 0
        for (i in 0 until k) { val r = dest(a, i); if (r != DISCARD) n += 1 shl (4 * r) }
        return n
    }

    fun forCards(k: Int): IntArray = if (k == 5) INITIAL else STREET

    fun isLegal(action: Int, b: Board): Boolean {
        val n = need[action]
        return (n and 15) <= 3 - b.n[0] && ((n shr 4) and 15) <= 5 - b.n[1] && ((n shr 8) and 15) <= 5 - b.n[2]
    }

    /** Builds an action from per-card destinations. */
    fun of(dests: IntArray): Int {
        var a = 0
        for (i in dests.indices) a = a or (dests[i] shl (2 * i))
        return a
    }
}
