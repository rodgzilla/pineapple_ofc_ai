package ofc.engine

/**
 * How a move turns out over many playouts: what each row ends up as, how
 * often the hand fouls or reaches fantasyland, and where the points come from.
 */
class Profile {
    var n = 0
    var foul = 0
    var fantasy = 0
    /** Final hand category counts per row (all playouts, fouled or not). */
    val cats = Array(3) { IntArray(9) }
    /** Royalties collected per row (only counted when the hand does not foul). */
    val royalties = DoubleArray(3)
    val rowWins = IntArray(3)
    val rowLosses = IntArray(3)
    var scoops = 0
    var scooped = 0

    // Expected-value components; they add up to the move's value.
    /** Row points including scoop bonuses, when neither side fouls. */
    var rowPoints = 0.0
    /** The 6-point penalty on playouts where this hand fouls. */
    var foulPoints = 0.0
    /** The 6 points collected when only the opponent fouls. */
    var oppFoulPoints = 0.0
    var royaltyPoints = 0.0
    var oppRoyaltyPoints = 0.0
    var fantasyPoints = 0.0
    var oppFantasyPoints = 0.0

    val value get() = (rowPoints + foulPoints + oppFoulPoints + royaltyPoints + oppRoyaltyPoints +
        fantasyPoints + oppFantasyPoints) / n

    fun add(me: Final, opp: Final) {
        n++
        cats[TOP][Eval.category(me.vTop)]++
        cats[MID][Eval.category(me.vMid)]++
        cats[BOT][Eval.category(me.vBot)]++
        if (me.fantasy) { fantasy++; fantasyPoints += Rules.fantasyValue }
        if (opp.fantasy) oppFantasyPoints -= Rules.fantasyValue
        // The opponent's royalties are paid whenever they do not foul (unless both foul),
        // so they are booked separately from this hand's own fouling.
        if (me.foul) {
            foul++
            if (!opp.foul) { foulPoints -= 6.0; oppRoyaltyPoints -= opp.royalties }
            return
        }
        royalties[TOP] += Eval.royaltyTop(me.vTop)
        royalties[MID] += Eval.royaltyMiddle(me.vMid)
        royalties[BOT] += Eval.royaltyBottom(me.vBot)
        royaltyPoints += me.royalties
        if (opp.foul) { oppFoulPoints += 6.0; return }
        oppRoyaltyPoints -= opp.royalties
        val t = Integer.signum(me.vTop - opp.vTop)
        val m = Integer.signum(me.vMid - opp.vMid)
        val b = Integer.signum(me.vBot - opp.vBot)
        if (t > 0) rowWins[TOP]++ else if (t < 0) rowLosses[TOP]++
        if (m > 0) rowWins[MID]++ else if (m < 0) rowLosses[MID]++
        if (b > 0) rowWins[BOT]++ else if (b < 0) rowLosses[BOT]++
        var w = t + m + b
        if (w == 3) { w = 6; scoops++ } else if (w == -3) { w = -6; scooped++ }
        rowPoints += w
    }

    fun merge(o: Profile) {
        n += o.n; foul += o.foul; fantasy += o.fantasy
        for (r in 0..2) {
            for (c in 0 until 9) cats[r][c] += o.cats[r][c]
            royalties[r] += o.royalties[r]; rowWins[r] += o.rowWins[r]; rowLosses[r] += o.rowLosses[r]
        }
        scoops += o.scoops; scooped += o.scooped
        rowPoints += o.rowPoints; foulPoints += o.foulPoints; oppFoulPoints += o.oppFoulPoints
        royaltyPoints += o.royaltyPoints; oppRoyaltyPoints += o.oppRoyaltyPoints
        fantasyPoints += o.fantasyPoints; oppFantasyPoints += o.oppFantasyPoints
    }

    fun pct(count: Int) = Math.round(100.0 * count / n).toInt()
}

/** A generated explanation of why one move beats another. */
class Explanation(
    /** What the best move is building, row by row. */
    val plan: List<String>,
    /** Where the difference to the compared move comes from, largest effect first. */
    val reasons: List<String>,
    /** Side-by-side numbers: label, best move, compared move. */
    val table: List<Triple<String, String, String>>,
)

/** Turns playout profiles into plain-language explanations. Pure templating: no model involved. */
object Explainer {
    /** Effects smaller than this many points are not worth a sentence. */
    private const val MIN_EFFECT = 0.25
    private val ROW = arrayOf("Top", "Middle", "Bottom")
    private val CAT = arrayOf(
        "high card", "a pair", "two pair", "trips", "a straight",
        "a flush", "a full house", "quads", "a straight flush",
    )

    /**
     * @param best profile of the best move
     * @param other profile of the move it is compared with (the player's, or the runner-up)
     * @param otherIsYours whether [other] is the player's own move
     */
    fun explain(best: Profile, other: Profile, otherIsYours: Boolean): Explanation {
        val plan = ArrayList<String>()
        for (r in 0..2) plan.add(rowPlan(r, best))
        plan.add("It fouls ${best.pct(best.foul)}% of the time and reaches fantasyland ${best.pct(best.fantasy)}%.")

        val who = if (otherIsYours) "yours" else "the runner-up"
        val reasons = ArrayList<Pair<Double, String>>()
        fun per(p: Profile, x: Double) = x / p.n

        val dFl = per(best, best.fantasyPoints) - per(other, other.fantasyPoints)
        if (Math.abs(dFl) >= MIN_EFFECT) reasons.add(dFl to
            "Fantasyland ${moreLess(dFl)} often (${best.pct(best.fantasy)}% vs ${other.pct(other.fantasy)}% for $who): ${pts(dFl)}.")

        val dFoul = per(best, best.foulPoints) - per(other, other.foulPoints)
        if (Math.abs(dFoul) >= MIN_EFFECT) reasons.add(dFoul to
            "Fouls ${if (dFoul > 0) "less" else "more"} often (${best.pct(best.foul)}% vs ${other.pct(other.foul)}%), and a foul costs 6 points plus everything the hand would have earned: ${pts(dFoul)} on the penalty alone.")

        val dRoy = per(best, best.royaltyPoints) - per(other, other.royaltyPoints)
        if (Math.abs(dRoy) >= MIN_EFFECT) {
            var row = 0
            var big = 0.0
            for (r in 0..2) {
                val d = per(best, best.royalties[r]) - per(other, other.royalties[r])
                if (Math.abs(d) > Math.abs(big)) { big = d; row = r }
            }
            var where = ""
            if (Math.signum(big) == Math.signum(dRoy)) {
                where = ", mostly on the ${ROW[row].lowercase()}"
                // name the paying hand whose frequency changes the most in that row
                val minPaying = when (row) { TOP -> Eval.PAIR; MID -> Eval.TRIPS; else -> Eval.STRAIGHT }
                var cat = -1
                var catDiff = 0.0
                for (c in minPaying..8) {
                    val d = best.cats[row][c].toDouble() / best.n - other.cats[row][c].toDouble() / other.n
                    if (Math.abs(d) > Math.abs(catDiff)) { catDiff = d; cat = c }
                }
                if (cat >= 0 && Math.abs(catDiff) >= 0.04) {
                    where += ": ${CAT[cat]} there ${best.pct(best.cats[row][cat])}% vs ${other.pct(other.cats[row][cat])}%"
                }
            }
            val figures = "%.1f vs %.1f per hand".format(per(best, best.royaltyPoints), per(other, other.royaltyPoints))
            reasons.add(dRoy to "Collects ${if (dRoy > 0) "more" else "fewer"} royalties ($figures$where): ${pts(dRoy)}.")
        }

        val dRows = per(best, best.rowPoints) - per(other, other.rowPoints)
        if (Math.abs(dRows) >= MIN_EFFECT) {
            var row = 0
            var big = 0.0
            for (r in 0..2) {
                val d = (best.rowWins[r] - best.rowLosses[r]).toDouble() / best.n -
                    (other.rowWins[r] - other.rowLosses[r]).toDouble() / other.n
                if (Math.abs(d) > Math.abs(big)) { big = d; row = r }
            }
            val where = if (Math.signum(big) == Math.signum(dRows) && best.pct(best.rowWins[row]) != other.pct(other.rowWins[row]))
                ", mainly the ${ROW[row].lowercase()} (won ${best.pct(best.rowWins[row])}% vs ${other.pct(other.rowWins[row])}%)" else ""
            reasons.add(dRows to "${if (dRows > 0) "Wins more" else "Wins fewer"} row points$where: ${pts(dRows)}.")
        }

        val dOther = (per(best, best.oppFoulPoints + best.oppRoyaltyPoints + best.oppFantasyPoints) -
            per(other, other.oppFoulPoints + other.oppRoyaltyPoints + other.oppFantasyPoints))
        if (Math.abs(dOther) >= 2 * MIN_EFFECT) reasons.add(dOther to
            "Effect on the opponent's hand (the cards each move leaves them): ${pts(dOther)}.")

        val sorted = reasons.sortedByDescending { Math.abs(it.first) }.map { it.second }.toMutableList()
        if (sorted.isEmpty()) sorted.add("No single factor stands out: the edge is spread thinly across fouls, royalties and rows.")

        val table = listOf(
            Triple("Fantasyland", "${best.pct(best.fantasy)}%", "${other.pct(other.fantasy)}%"),
            Triple("Fouls", "${best.pct(best.foul)}%", "${other.pct(other.foul)}%"),
            Triple("Royalties", "%.1f".format(per(best, best.royaltyPoints)), "%.1f".format(per(other, other.royaltyPoints))),
            Triple("Row points", "%+.1f".format(per(best, best.rowPoints)), "%+.1f".format(per(other, other.rowPoints))),
        )
        return Explanation(plan, sorted, table)
    }

    /** One line on what a row usually becomes, leading with hands that pay. */
    private fun rowPlan(r: Int, p: Profile): String {
        val c = p.cats[r]
        // A row whose outcome is already fixed.
        val sure = (0..8).firstOrNull { c[it] * 100 >= 99 * p.n }
        if (sure != null) {
            val tail = if (r == TOP && p.fantasy * 20 >= p.n) " — fantasyland if the hand holds up (${p.pct(p.fantasy)}%)" else ""
            return "${ROW[r]} is settled: ${CAT[sure]}$tail."
        }
        if (r == TOP) {
            val avg = p.royalties[TOP] / p.n
            val parts = ArrayList<String>()
            for (cat in intArrayOf(Eval.TRIPS, Eval.PAIR, Eval.HIGH)) {
                if (p.pct(c[cat]) >= 1) parts.add("${CAT[cat]} ${p.pct(c[cat])}%")
            }
            val tail = if (p.fantasy * 20 >= p.n) " — the fantasyland row (QQ+ without fouling ${p.pct(p.fantasy)}%)"
            else if (avg >= 0.5) " — worth %.1f in royalties on average".format(avg) else ""
            return "Top ends as ${parts.joinToString(", ")}$tail."
        }
        val minPaying = if (r == MID) Eval.TRIPS else Eval.STRAIGHT
        val paying = (8 downTo minPaying).filter { c[it] * 100 >= 4 * p.n }.sortedByDescending { c[it] }
        val plain = (minPaying - 1 downTo 0).sortedByDescending { c[it] }.filter { c[it] * 100 >= 10 * p.n }.take(2)
        val sb = StringBuilder("${ROW[r]} ")
        if (paying.isNotEmpty()) {
            sb.append("is drawing to ")
            sb.append(paying.joinToString(", ") { "${CAT[it]} (${p.pct(c[it])}%)" })
            if (plain.isNotEmpty()) sb.append("; otherwise ").append(plain.joinToString(" or ") { "${CAT[it]} ${p.pct(c[it])}%" })
        } else {
            sb.append("has no real draw: it ends as ")
            sb.append(plain.joinToString(" or ") { "${CAT[it]} (${p.pct(c[it])}%)" })
        }
        sb.append(".")
        return sb.toString()
    }

    private fun moreLess(d: Double) = if (d > 0) "more" else "less"
    private fun pts(d: Double) = "%+.1f pts".format(d)
}
