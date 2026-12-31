package ofc.engine

/** Something that picks a move for the player to act. Must only use what that player can see. */
fun interface Agent {
    fun act(real: Sim, p: Int, cards: IntArray, off: Int, k: Int): Int
}

/** Plays the network's favourite move (optionally softmax-sampled at [temp] points). */
class NetAgent(private val net: Net?, private val temp: Float = 0f, seed: Long = 99) : Agent {
    private val mirror = Sim(net, seed)
    private val rng = Rng(seed)

    override fun act(real: Sim, p: Int, cards: IntArray, off: Int, k: Int): Int {
        mirror.copyViewFrom(real, p)
        var pick = mirror.evaluate(p, cards, off, k)
        if (net == null) {
            pick = rng.nextInt(mirror.nActs)
        } else if (temp > 0f) {
            val vmax = mirror.vals[pick]
            var sum = 0.0
            for (i in 0 until mirror.nActs) sum += Math.exp(((mirror.vals[i] - vmax) / temp).toDouble())
            var u = rng.nextFloat() * sum
            for (i in 0 until mirror.nActs) {
                u -= Math.exp(((mirror.vals[i] - vmax) / temp).toDouble())
                if (u <= 0) { pick = i; break }
            }
        }
        return mirror.acts[pick]
    }
}

class SearchAgent(
    private val searcher: Searcher,
    private val timeMs: Long,
    private val maxSeeds: Int,
) : Agent {
    override fun act(real: Sim, p: Int, cards: IntArray, off: Int, k: Int): Int =
        searcher.search(real, p, cards, off, k, timeMs, maxSeeds).best
}

object HandRunner {
    /**
     * Plays one hand on [sim] from a shuffled [deck]. Players flagged in
     * [fl0]/[fl1] are in fantasyland and set 14 cards with [solver]; the
     * others act street by street, [first] moving first.
     *
     * @param afterMove called after each normal move with the player who moved
     */
    fun play(
        sim: Sim, deck: IntArray, first: Int, fl0: Boolean, fl1: Boolean,
        solver: FlSolver, agents: Array<Agent>, afterMove: ((Int) -> Unit)? = null,
    ) {
        sim.reset(fl0, fl1)
        var pos = 0
        val tmp = Board()
        for (p in 0..1) {
            if (!sim.hidden[p]) continue
            val hand = IntArray(Rules.FANTASY_CARDS) { deck[pos + it] }
            pos += Rules.FANTASY_CARDS
            solver.solve(hand, tmp)
            sim.setFantasyBoard(p, tmp)
        }
        for (street in 1..5) {
            val k = if (street == 1) 5 else 3
            for (t in 0..1) {
                val p = if (t == 0) first else 1 - first
                if (sim.hidden[p]) continue
                val a = agents[p].act(sim, p, deck, pos, k)
                sim.apply(p, a, deck, pos, k)
                pos += k
                afterMove?.invoke(p)
            }
        }
    }
}
