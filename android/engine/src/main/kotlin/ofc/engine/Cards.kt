package ofc.engine

/**
 * Cards are ints 0..51: `card = rank * 4 + suit`, rank 0 = deuce .. 12 = ace,
 * suits 0..3 = clubs, diamonds, hearts, spades.
 */
object Cards {
    const val N = 52
    private const val RANKS = "23456789TJQKA"
    private const val SUITS = "cdhs"

    fun rank(c: Int) = c shr 2
    fun suit(c: Int) = c and 3
    fun of(rank: Int, suit: Int) = rank * 4 + suit

    fun str(c: Int): String = if (c < 0) "--" else "${RANKS[rank(c)]}${SUITS[suit(c)]}"

    fun parse(s: String): Int {
        val r = RANKS.indexOf(s[0].uppercaseChar())
        val su = SUITS.indexOf(s[1].lowercaseChar())
        require(r >= 0 && su >= 0) { "bad card $s" }
        return of(r, su)
    }

    fun parseAll(s: String): IntArray =
        s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { parse(it) }.toIntArray()
}

/** Small, fast, seedable RNG (xorshift64*), one instance per thread. */
class Rng(seed: Long) {
    private var s = if (seed == 0L) -0x61c8864680b583ebL else seed

    init { repeat(4) { nextLong() } }

    fun nextLong(): Long {
        s = s xor (s ushr 12)
        s = s xor (s shl 25)
        s = s xor (s ushr 27)
        return s * 2685821657736338717L
    }

    fun nextInt(bound: Int): Int = (((nextLong() ushr 33) * bound) ushr 31).toInt()
    fun nextFloat(): Float = (nextLong() ushr 40) * (1f / (1 shl 24))

    /** Fisher-Yates shuffle of a[0 until n]. */
    fun shuffle(a: IntArray, n: Int = a.size) {
        for (i in n - 1 downTo 1) {
            val j = nextInt(i + 1)
            val t = a[i]; a[i] = a[j]; a[j] = t
        }
    }
}
