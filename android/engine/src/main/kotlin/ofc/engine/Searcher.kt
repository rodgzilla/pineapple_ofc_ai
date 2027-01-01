package ofc.engine

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Monte Carlo search on top of the value network.
 *
 * The network shortlists candidate moves. Each is then scored by playing the
 * rest of the hand many times: unseen cards are dealt at random and both
 * players follow the network. All candidates see the same deals (common
 * random numbers), and candidates that fall significantly behind the leader
 * are dropped so the budget concentrates on the close decisions.
 */
class Searcher(val net: Net, val tables: RowTables, val threads: Int) {

    class Result(
        /** Legal actions, best first. */
        val actions: IntArray,
        /** Expected value in points for each action (rollout mean, or the network's estimate if not rolled out). */
        val values: FloatArray,
        /** Rollouts behind each value (0 = network estimate only). */
        val rollouts: IntArray,
        /**
         * Standard error of each action's deficit to the best one, measured on
         * the deals both were played on (0 for the best, NaN if not rolled out).
         */
        val deficitSe: FloatArray = FloatArray(actions.size) { Float.NaN },
        /** True when nothing was sampled: the values are exact for the cards this player has not seen. */
        val exact: Boolean = false,
    ) {
        val best get() = actions[0]
        fun valueOf(action: Int): Float = values[actions.indexOf(action)]
    }

    private class Worker(net: Net, tables: RowTables, seed: Long) {
        val sim = Sim(net, seed)
        /** Scratch state for playouts inside playouts. */
        val inner = Sim(net, seed + 1)
        val deck = IntArray(52)
        val innerDeck = IntArray(52)
        val tail = TailSolver()
        var exactValue = 0.0
        val candA = IntArray(8)
        val candPrior = FloatArray(8)
        val candSum = DoubleArray(8)
        val solver = FlSolver(tables)
        val hand = IntArray(Rules.FANTASY_CARDS)
    }

    private class FlSample(val board: Board, val mask: Long)

    private val pool = Executors.newFixedThreadPool(threads) { r ->
        Thread(r, "ofc-search").apply { isDaemon = true }
    }
    /** Runs the per-thread tasks; a single-threaded searcher runs inline (used for data generation). */
    private fun <T> runAll(tasks: List<Callable<T>>): List<java.util.concurrent.Future<T>> =
        if (threads == 1) tasks.map { java.util.concurrent.CompletableFuture.completedFuture(it.call()) }
        else pool.invokeAll(tasks)

    private val workers = Array(threads) { Worker(net, tables, 1000L + it) }
    private val view = Sim(net, 7)
    private val seedCounter = AtomicLong(0x1234567)

    var maxCandidates = 8
    var priorMargin = 5f
    var flSamples = 48
    var eliminationZ = 3.0

    /**
     * End every playout with the exact average over the last mover's final
     * draw (best placement for each draw) instead of one random draw.
     */
    var exactTail = true
    /**
     * Choose the second-to-last move of the hand by exact calculation (try
     * each placement, solve the rest exactly) instead of asking the network.
     */
    var exactFinal = true
    /**
     * Inner search: the searching player's next decision inside each playout
     * is made by running this many playouts for each of its best
     * [nestedCandidates] moves, blended with the network's opinion (which
     * counts as [nestedPrior] playouts). 0 = follow the network.
     */
    var nested = 0
    var nestedCandidates = 3
    var nestedPrior = 8f

    fun shutdown() = pool.shutdown()

    /**
     * Chooses a move for player [p] in [root], who has been dealt
     * `cards[off until off + k]`. Only information visible to [p] is used.
     *
     * @param timeMs thinking time budget
     * @param maxSeeds cap on rollouts per candidate
     * @param include an action to roll out even if the network dislikes it (for move feedback)
     */
    @Synchronized
    fun search(
        root: Sim, p: Int, cards: IntArray, off: Int, k: Int,
        timeMs: Long, maxSeeds: Int = 4096, include: Int = -1,
    ): Result {
        val deadline = System.nanoTime() + timeMs * 1_000_000
        val q = 1 - p
        view.copyViewFrom(root, p)
        view.evaluate(p, cards, off, k)
        val nActs = view.nActs
        val acts = view.acts.copyOf(nActs)
        val prior = view.vals.copyOf(nActs)
        val byPrior = (0 until nActs).sortedByDescending { prior[it] }

        // What this player has not seen.
        val seen = BooleanArray(52)
        for (pl in 0..1) for (c in view.boards[pl].c) if (c >= 0) seen[c] = true
        for (i in 0 until view.nDisc[p]) seen[view.disc[p][i]] = true
        for (i in 0 until k) seen[cards[off + i]] = true
        val unknown = (0 until 52).filter { !seen[it] }.toIntArray()

        // Remaining turns after this move: (player, cards dealt).
        val oppHidden = view.hidden[q]
        val myCount = view.boards[p].count()
        val street = if (myCount == 0) 1 else (myCount - 5) / 2 + 2
        val turnP = ArrayList<Int>()
        val turnK = ArrayList<Int>()
        if (oppHidden) {
            for (s in street + 1..5) { turnP.add(p); turnK.add(3) }
        } else if (view.boards[q].count() == myCount) {
            turnP.add(q); turnK.add(if (street == 1) 5 else 3)
            for (s in street + 1..5) { turnP.add(p); turnK.add(3); turnP.add(q); turnK.add(3) }
        } else {
            for (s in street + 1..5) { turnP.add(q); turnK.add(3); turnP.add(p); turnK.add(3) }
        }
        val tp = turnP.toIntArray()
        val tk = turnK.toIntArray()
        // Nothing left to sample: the hand is over after this move, or only the
        // opponent's final street remains and that is solved exactly.
        val deterministic = !oppHidden && (tp.isEmpty() || (exactTail && tp.size == 1 && myCount == 11))

        // Shortlist.
        val cand = ArrayList<Int>()
        for (i in byPrior) {
            if (cand.size >= maxCandidates) break
            if (prior[i] < prior[byPrior[0]] - priorMargin && cand.size >= 2) break
            cand.add(i)
        }
        if (deterministic) {
            // Every move can be valued exactly and cheaply: no need to trust the shortlist.
            cand.clear()
            cand.addAll(byPrior)
        }
        if (include >= 0) {
            val idx = acts.indexOf(include)
            if (idx >= 0 && idx !in cand) cand.add(idx)
        }
        val nc = cand.size
        val seedCap = if (deterministic) 1 else maxSeeds
        val seedBase = seedCounter.addAndGet(0x9E3779B97F4A7C15uL.toLong())

        // Opponent in fantasyland: sample hands they might hold and how they would set them.
        var samples: List<FlSample> = emptyList()
        if (oppHidden) {
            samples = runAll((0 until threads).map { t ->
                Callable {
                    val w = workers[t]
                    val out = ArrayList<FlSample>()
                    val rng = Rng(seedBase xor (t + 1) * 0x5851F42D4C957F2DL)
                    var i = t
                    while (i < flSamples) {
                        System.arraycopy(unknown, 0, w.deck, 0, unknown.size)
                        rng.shuffle(w.deck, unknown.size)
                        System.arraycopy(w.deck, 0, w.hand, 0, w.hand.size)
                        val b = Board()
                        w.solver.solve(w.hand, b)
                        var m = 0L
                        for (c in w.hand) m = m or (1L shl c)
                        out.add(FlSample(b, m))
                        i += threads
                    }
                    out
                }
            }).flatMap { it.get() }
        }

        val results = Array(nc) { FloatArray(seedCap) }
        val alive = BooleanArray(nc) { true }
        var nAlive = nc
        val ran = IntArray(nc)
        var done = 0
        val sign = if (p == 0) 1f else -1f

        while (done < seedCap && (nAlive > 1 || done == 0 || include >= 0)) {
            if (done > 0 && System.nanoTime() >= deadline) break
            val batch = minOf(seedCap - done, threads * 2)
            val from = done
            runAll((0 until threads).map { t ->
                Callable {
                    val w = workers[t]
                    val sim = w.sim
                    var s = from + t
                    while (s < from + batch) {
                        val rng = Rng(seedBase + s)
                        var n = 0
                        var sample: FlSample? = null
                        if (oppHidden) {
                            sample = samples[s % samples.size]
                            for (c in unknown) if ((sample.mask shr c) and 1L == 0L) w.deck[n++] = c
                        } else {
                            System.arraycopy(unknown, 0, w.deck, 0, unknown.size)
                            n = unknown.size
                        }
                        rng.shuffle(w.deck, n)
                        for (ci in 0 until nc) {
                            if (!alive[ci]) continue
                            sim.copyFrom(view)
                            if (sample != null) sim.setFantasyBoard(q, sample.board)
                            sim.apply(p, acts[cand[ci]], cards, off, k)
                            results[ci][s] = (sign * playout(w, sim, tp, tk, 0, w.deck, 0, n, p, true, rng)).toFloat()
                        }
                        s += threads
                    }
                }
            }).forEach { it.get() }
            done += batch
            for (ci in 0 until nc) if (alive[ci]) ran[ci] = done

            // Drop candidates that are significantly worse than the leader on the same deals.
            if (done >= 32 && nAlive > 1) {
                var lead = -1
                var leadMean = Double.NEGATIVE_INFINITY
                for (ci in 0 until nc) if (alive[ci]) {
                    val m = mean(results[ci], done)
                    if (m > leadMean) { leadMean = m; lead = ci }
                }
                for (ci in 0 until nc) {
                    if (!alive[ci] || ci == lead) continue
                    if (include >= 0 && acts[cand[ci]] == include) continue
                    var sum = 0.0; var sq = 0.0
                    val a = results[lead]; val b = results[ci]
                    for (s in 0 until done) { val d = (a[s] - b[s]).toDouble(); sum += d; sq += d * d }
                    val m = sum / done
                    val se = Math.sqrt(maxOf(sq / done - m * m, 1e-9) / done)
                    if (m > eliminationZ * se) { alive[ci] = false; nAlive-- }
                }
            }
        }

        // Final ranking: survivors by rollout mean, then eliminated candidates, then the rest by prior.
        val value = FloatArray(nActs) { prior[it] }
        val count = IntArray(nActs)
        for (ci in 0 until nc) {
            value[cand[ci]] = mean(results[ci], ran[ci]).toFloat()
            count[cand[ci]] = ran[ci]
        }
        val aliveSet = HashSet<Int>()
        for (ci in 0 until nc) if (alive[ci]) aliveSet.add(cand[ci])
        val candSet = cand.toHashSet()
        val order = (0 until nActs).sortedWith(
            compareBy<Int> { if (it in aliveSet) 0 else if (it in candSet) 1 else 2 }
                .thenByDescending { value[it] }
        )
        val se = FloatArray(nActs) { Float.NaN }
        val lead = cand.indexOf(order[0])
        if (lead >= 0) {
            for (ci in 0 until nc) {
                if (ci == lead) { se[cand[ci]] = 0f; continue }
                val n = minOf(ran[ci], ran[lead])
                if (deterministic) { se[cand[ci]] = 0f; continue }
                if (n < 2) continue
                var sum = 0.0; var sq = 0.0
                val a = results[lead]; val b = results[ci]
                for (i in 0 until n) { val d = (a[i] - b[i]).toDouble(); sum += d; sq += d * d }
                val m = sum / n
                se[cand[ci]] = Math.sqrt(maxOf(sq / n - m * m, 0.0) / n).toFloat()
            }
        }
        return Result(
            IntArray(nActs) { acts[order[it]] },
            FloatArray(nActs) { value[order[it]] },
            IntArray(nActs) { count[order[it]] },
            FloatArray(nActs) { se[order[it]] },
            deterministic,
        )
    }

    /**
     * Plays the remaining turns `tp[from..]` on [sim] from `deck[pos until n]`
     * and returns the result for player 0.
     *
     * @param hero the searching player, whose next decision may use the inner search
     * @param deep whether the expensive refinements (inner search, exact second-to-last move) apply
     */
    private fun playout(
        w: Worker, sim: Sim, tp: IntArray, tk: IntArray, from: Int,
        deck: IntArray, pos0: Int, n: Int, hero: Int, deep: Boolean, rng: Rng?,
    ): Double {
        var pos = pos0
        var nestedLeft = deep && nested > 0
        for (i in from until tp.size) {
            val pl = tp[i]
            val k = tk[i]
            val lastTurn = i == tp.size - 1
            // Only the last mover's final street is left and the other player is done: solve it exactly.
            if (lastTurn && exactTail && sim.boards[pl].count() == 11 && sim.boards[1 - pl].isComplete()) {
                return w.tail.value(sim, pl, deck, pos, n)
            }
            if (lastTurn && sim.boards[pl].count() == 11 && sim.boards[1 - pl].isComplete()) {
                sim.chooseFinalExact(pl, deck, pos)
            } else if (deep && exactFinal && exactTail && i == tp.size - 2 && sim.boards[pl].count() == 11 &&
                sim.boards[1 - pl].count() == 11
            ) {
                // Second-to-last move of the hand: every placement can be valued exactly.
                exactSecondToLast(w, sim, pl, deck, pos, n)
                return if (pl == 0) w.exactValue else -w.exactValue
            } else if (nestedLeft && pl == hero) {
                nestedLeft = false
                sim.apply(pl, innerChoice(w, sim, tp, tk, i, deck, pos, n, hero, rng!!), deck, pos, k)
            } else {
                sim.chooseAndApply(pl, deck, pos, k, 0f)
            }
            pos += k
        }
        return sim.result0().toDouble()
    }

    /**
     * Best second-to-last move for [pl]: each placement is valued by solving
     * the opponent's final street exactly. Leaves its value (for [pl]) in the worker.
     */
    private fun exactSecondToLast(w: Worker, sim: Sim, pl: Int, deck: IntArray, pos: Int, n: Int): Int {
        val b = sim.boards[pl]
        var bestA = -1
        var bestV = Double.NEGATIVE_INFINITY
        for (a in Actions.STREET) {
            if (!Actions.isLegal(a, b)) continue
            for (c in 0 until 3) { val d = Actions.dest(a, c); if (d != Actions.DISCARD) b.add(d, deck[pos + c]) }
            val v0 = w.tail.value(sim, 1 - pl, deck, pos + 3, n)
            for (c in 2 downTo 0) { val d = Actions.dest(a, c); if (d != Actions.DISCARD) b.removeLast(d) }
            val v = if (pl == 0) v0 else -v0
            if (v > bestV) { bestV = v; bestA = a }
        }
        w.exactValue = bestV
        return bestA
    }

    /** The hero's move at turn [i], chosen by a small search rather than by the network alone. */
    private fun innerChoice(
        w: Worker, sim: Sim, tp: IntArray, tk: IntArray, i: Int,
        deck: IntArray, pos: Int, n: Int, hero: Int, rng: Rng,
    ): Int {
        val k = tk[i]
        val bestIdx = sim.evaluate(hero, deck, pos, k)
        // shortlist by the network
        var nc = 0
        val used = BooleanArray(sim.nActs)
        while (nc < nestedCandidates && nc < sim.nActs) {
            var b = -1
            for (j in 0 until sim.nActs) if (!used[j] && (b < 0 || sim.vals[j] > sim.vals[b])) b = j
            if (nc > 0 && sim.vals[b] < sim.vals[bestIdx] - 3f) break
            used[b] = true
            w.candA[nc] = sim.acts[b]; w.candPrior[nc] = sim.vals[b]; w.candSum[nc] = 0.0
            nc++
        }
        if (nc == 1) return w.candA[0]
        val rest = n - (pos + k)
        val sign = if (hero == 0) 1.0 else -1.0
        for (m in 0 until nested) {
            System.arraycopy(deck, pos + k, w.innerDeck, 0, rest)
            rng.shuffle(w.innerDeck, rest)
            for (c in 0 until nc) {
                w.inner.copyFrom(sim)
                w.inner.apply(hero, w.candA[c], deck, pos, k)
                w.candSum[c] += sign * playout(w, w.inner, tp, tk, i + 1, w.innerDeck, 0, rest, hero, false, null)
            }
        }
        var best = 0
        var bestScore = Double.NEGATIVE_INFINITY
        for (c in 0 until nc) {
            val score = (nestedPrior * w.candPrior[c] + w.candSum[c]) / (nestedPrior + nested)
            if (score > bestScore) { bestScore = score; best = c }
        }
        return w.candA[best]
    }

    /**
     * Plays each of [actions] out [seeds] times (the same deals for all of
     * them) and records how the hands end. Neither player may be in fantasyland.
     */
    @Synchronized
    fun profile(root: Sim, p: Int, cards: IntArray, off: Int, k: Int, actions: IntArray, seeds: Int): Array<Profile> {
        val q = 1 - p
        view.copyViewFrom(root, p)
        require(!view.hidden[q] && !view.hidden[p])
        val seen = BooleanArray(52)
        for (pl in 0..1) for (c in view.boards[pl].c) if (c >= 0) seen[c] = true
        for (i in 0 until view.nDisc[p]) seen[view.disc[p][i]] = true
        for (i in 0 until k) seen[cards[off + i]] = true
        val unknown = (0 until 52).filter { !seen[it] }.toIntArray()
        val myCount = view.boards[p].count()
        val street = if (myCount == 0) 1 else (myCount - 5) / 2 + 2
        val turnP = ArrayList<Int>(); val turnK = ArrayList<Int>()
        if (view.boards[q].count() == myCount) {
            turnP.add(q); turnK.add(if (street == 1) 5 else 3)
            for (s in street + 1..5) { turnP.add(p); turnK.add(3); turnP.add(q); turnK.add(3) }
        } else {
            for (s in street + 1..5) { turnP.add(q); turnK.add(3); turnP.add(p); turnK.add(3) }
        }
        val tp = turnP.toIntArray(); val tk = turnK.toIntArray()
        val seedBase = seedCounter.addAndGet(0x9E3779B97F4A7C15uL.toLong())
        val parts = runAll((0 until threads).map { t ->
            Callable {
                val w = workers[t]
                val sim = w.sim
                val out = Array(actions.size) { Profile() }
                var s = t
                while (s < seeds) {
                    System.arraycopy(unknown, 0, w.deck, 0, unknown.size)
                    Rng(seedBase + s).shuffle(w.deck, unknown.size)
                    for (ai in actions.indices) {
                        sim.copyFrom(view)
                        sim.apply(p, actions[ai], cards, off, k)
                        var pos = 0
                        for (i in tp.indices) {
                            val pl = tp[i]
                            val eleven = sim.boards[pl].count() == 11
                            if (i == tp.size - 1 && eleven && sim.boards[1 - pl].isComplete()) {
                                sim.chooseFinalExact(pl, w.deck, pos)
                            } else if (exactFinal && i == tp.size - 2 && eleven && sim.boards[1 - pl].count() == 11) {
                                sim.apply(pl, exactSecondToLast(w, sim, pl, w.deck, pos, unknown.size), w.deck, pos, 3)
                            } else {
                                sim.chooseAndApply(pl, w.deck, pos, tk[i], 0f)
                            }
                            pos += tk[i]
                        }
                        val f = sim.finals()
                        out[ai].add(f[p], f[q])
                    }
                    s += threads
                }
                out
            }
        }).map { it.get() }
        return Array(actions.size) { ai -> Profile().also { m -> for (part in parts) m.merge(part[ai]) } }
    }

    private fun mean(a: FloatArray, n: Int): Double {
        var s = 0.0
        for (i in 0 until n) s += a[i]
        return s / n
    }
}
