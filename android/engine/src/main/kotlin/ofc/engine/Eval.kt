package ofc.engine

/**
 * Hand evaluation. A hand value is `category shl 20 or tiebreak` where the
 * tiebreak is five 4-bit ranks (1..13, 0 = no card). Three-card (top row)
 * values use the same encoding, so values of different rows are directly
 * comparable for the fouling rule.
 */
object Eval {
    const val HIGH = 0
    const val PAIR = 1
    const val TWO_PAIR = 2
    const val TRIPS = 3
    const val STRAIGHT = 4
    const val FLUSH = 5
    const val FULL_HOUSE = 6
    const val QUADS = 7
    const val STRAIGHT_FLUSH = 8

    fun category(v: Int) = v shr 20
    /** Rank index (0..12) of the most significant tiebreak card. */
    fun topRank(v: Int) = ((v shr 16) and 15) - 1

    private fun pack(cat: Int, a: Int, b: Int, c: Int, d: Int, e: Int): Int =
        (cat shl 20) or (a shl 16) or (b shl 12) or (c shl 8) or (d shl 4) or e

    fun eval3(c0: Int, c1: Int, c2: Int): Int {
        var a = (c0 shr 2) + 1
        var b = (c1 shr 2) + 1
        var c = (c2 shr 2) + 1
        var t: Int
        if (a < b) { t = a; a = b; b = t }
        if (b < c) { t = b; b = c; c = t }
        if (a < b) { t = a; a = b; b = t }
        return if (a == b) {
            if (b == c) pack(TRIPS, a, 0, 0, 0, 0) else pack(PAIR, a, c, 0, 0, 0)
        } else if (b == c) {
            pack(PAIR, b, a, 0, 0, 0)
        } else {
            pack(HIGH, a, b, c, 0, 0)
        }
    }

    fun eval5(c0: Int, c1: Int, c2: Int, c3: Int, c4: Int): Int {
        var a = (c0 shr 2) + 1
        var b = (c1 shr 2) + 1
        var c = (c2 shr 2) + 1
        var d = (c3 shr 2) + 1
        var e = (c4 shr 2) + 1
        var t: Int
        // 9-comparator sorting network, descending
        if (a < b) { t = a; a = b; b = t }
        if (d < e) { t = d; d = e; e = t }
        if (c < e) { t = c; c = e; e = t }
        if (c < d) { t = c; c = d; d = t }
        if (a < d) { t = a; a = d; d = t }
        if (a < c) { t = a; a = c; c = t }
        if (b < e) { t = b; b = e; e = t }
        if (b < d) { t = b; b = d; d = t }
        if (b < c) { t = b; b = c; c = t }

        val flush = ((c0 xor c1) or (c0 xor c2) or (c0 xor c3) or (c0 xor c4)) and 3 == 0
        val m = (if (a == b) 8 else 0) or (if (b == c) 4 else 0) or
            (if (c == d) 2 else 0) or (if (d == e) 1 else 0)
        when (m) {
            0 -> {
                var hi = 0
                if (a - e == 4) hi = a
                else if (a == 13 && b == 4 && e == 1) hi = 4 // wheel
                return if (hi != 0) pack(if (flush) STRAIGHT_FLUSH else STRAIGHT, hi, 0, 0, 0, 0)
                else pack(if (flush) FLUSH else HIGH, a, b, c, d, e)
            }
            8 -> return pack(PAIR, a, c, d, e, 0)
            4 -> return pack(PAIR, b, a, d, e, 0)
            2 -> return pack(PAIR, c, a, b, e, 0)
            1 -> return pack(PAIR, d, a, b, c, 0)
            10 -> return pack(TWO_PAIR, a, c, e, 0, 0)
            9 -> return pack(TWO_PAIR, a, d, c, 0, 0)
            5 -> return pack(TWO_PAIR, b, d, a, 0, 0)
            12 -> return pack(TRIPS, a, d, e, 0, 0)
            6 -> return pack(TRIPS, b, a, e, 0, 0)
            3 -> return pack(TRIPS, c, a, b, 0, 0)
            13 -> return pack(FULL_HOUSE, a, d, 0, 0, 0)
            11 -> return pack(FULL_HOUSE, c, a, 0, 0, 0)
            14 -> return pack(QUADS, a, e, 0, 0, 0)
            7 -> return pack(QUADS, b, a, 0, 0, 0)
        }
        throw IllegalStateException("five of a kind")
    }

    fun royaltyTop(v: Int): Int {
        val r = topRank(v)
        return when (category(v)) {
            PAIR -> if (r >= 4) r - 3 else 0
            TRIPS -> 10 + r
            else -> 0
        }
    }

    fun royaltyMiddle(v: Int): Int = when (category(v)) {
        TRIPS -> 2
        STRAIGHT -> 4
        FLUSH -> 8
        FULL_HOUSE -> 12
        QUADS -> 20
        STRAIGHT_FLUSH -> if (topRank(v) == 12) 50 else 30
        else -> 0
    }

    fun royaltyBottom(v: Int): Int = when (category(v)) {
        STRAIGHT -> 2
        FLUSH -> 4
        FULL_HOUSE -> 6
        QUADS -> 10
        STRAIGHT_FLUSH -> if (topRank(v) == 12) 25 else 15
        else -> 0
    }

    /** Top row qualifies for fantasyland: QQ or better. */
    fun topEntersFantasy(v: Int): Boolean {
        val cat = category(v)
        return cat == TRIPS || (cat == PAIR && topRank(v) >= 10)
    }

    /** Staying in fantasyland: trips on top or quads or better on the bottom. */
    fun staysInFantasy(vTop: Int, vBot: Int): Boolean =
        category(vTop) == TRIPS || category(vBot) >= QUADS

    private val CAT_NAMES = arrayOf(
        "High card", "Pair", "Two pair", "Three of a kind", "Straight",
        "Flush", "Full house", "Four of a kind", "Straight flush",
    )

    fun describe(v: Int): String {
        val cat = category(v)
        if (cat == STRAIGHT_FLUSH && topRank(v) == 12) return "Royal flush"
        return CAT_NAMES[cat]
    }
}
