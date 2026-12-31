package ofc.engine

const val TOP = 0
const val MID = 1
const val BOT = 2

/** One player's 13-card layout: top 3, middle 5, bottom 5. */
class Board {
    /** Slots 0..2 top, 3..7 middle, 8..12 bottom; -1 = empty. */
    val c = IntArray(13) { -1 }
    val n = IntArray(3)

    fun add(row: Int, card: Int) {
        c[OFF[row] + n[row]] = card
        n[row]++
    }

    fun removeLast(row: Int) {
        n[row]--
        c[OFF[row] + n[row]] = -1
    }

    fun count() = n[0] + n[1] + n[2]
    fun isComplete() = count() == 13
    fun free(row: Int) = CAP[row] - n[row]

    fun clear() {
        c.fill(-1)
        n.fill(0)
    }

    fun copyFrom(o: Board) {
        System.arraycopy(o.c, 0, c, 0, 13)
        System.arraycopy(o.n, 0, n, 0, 3)
    }

    fun copy(): Board = Board().also { it.copyFrom(this) }

    fun row(row: Int): IntArray = IntArray(n[row]) { c[OFF[row] + it] }

    override fun toString(): String =
        (0..2).joinToString(" | ") { r -> row(r).joinToString(" ") { Cards.str(it) } }

    companion object {
        val OFF = intArrayOf(0, 3, 8)
        val CAP = intArrayOf(3, 5, 5)
    }
}

/** Evaluated complete board. */
class Final {
    var foul = false
    var vTop = 0
    var vMid = 0
    var vBot = 0
    /** Royalties (0 when fouled). */
    var royalties = 0
    /** Earns (or keeps) fantasyland for the next hand. */
    var fantasy = false

    fun set(b: Board, inFantasy: Boolean) {
        val c = b.c
        vTop = Eval.eval3(c[0], c[1], c[2])
        vMid = Eval.eval5(c[3], c[4], c[5], c[6], c[7])
        vBot = Eval.eval5(c[8], c[9], c[10], c[11], c[12])
        foul = vTop > vMid || vMid > vBot
        if (foul) {
            royalties = 0
            fantasy = false
        } else {
            royalties = Eval.royaltyTop(vTop) + Eval.royaltyMiddle(vMid) + Eval.royaltyBottom(vBot)
            fantasy = if (inFantasy) Eval.staysInFantasy(vTop, vBot) else Eval.topEntersFantasy(vTop)
        }
    }
}

object Scoring {
    /** Points won by [a] from [b] this hand (negative = lost). */
    fun score(a: Final, b: Final): Int {
        if (a.foul) return if (b.foul) 0 else -6 - b.royalties
        if (b.foul) return 6 + a.royalties
        var w = 0
        w += Integer.signum(a.vTop - b.vTop)
        w += Integer.signum(a.vMid - b.vMid)
        w += Integer.signum(a.vBot - b.vBot)
        if (w == 3) w = 6 else if (w == -3) w = -6
        return w + a.royalties - b.royalties
    }
}
