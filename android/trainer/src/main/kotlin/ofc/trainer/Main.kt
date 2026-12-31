package ofc.trainer

import ofc.engine.*
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

fun main(args: Array<String>) {
    val opts = HashMap<String, String>()
    var i = 1
    while (i < args.size) { opts[args[i].removePrefix("--")] = args[i + 1]; i += 2 }
    opts["fv"]?.let { Rules.fantasyValue = it.toFloat() }
    when (args.getOrNull(0)) {
        "gen" -> gen(opts)
        "match" -> match(opts)
        "bench" -> bench(opts)
        "show" -> show(opts)
        "puzzles" -> puzzles(opts)
        else -> println("usage: gen|match|bench --key value ...")
    }
}

fun loadNet(path: String?): Net? =
    if (path == null || path == "none") null else FileInputStream(path).use { Net.load(it) }

fun loadTables(path: String?): RowTables =
    if (path == null || path == "none") RowTables.synthetic() else FileInputStream(path).use { RowTables.load(it) }

val STREET_TEMP = floatArrayOf(0f, 6f, 3f, 1.5f, 1f, 1f)
const val SLOTS = 32
const val REC = SLOTS * 2 + 4

/** Self-play data generation: every position after a move, labelled with the final result. */
fun gen(o: Map<String, String>) {
    val net = loadNet(o["net"])
    val tables = loadTables(o["tables"])
    val hands = o["hands"]!!.toInt()
    val temp = (o["temp"] ?: "0.3").toFloat()
    val flProb = (o["flprob"] ?: "0.12").toFloat()
    val epsilon = (o["epsilon"] ?: "0.05").toFloat()
    val threads = (o["threads"] ?: "4").toInt()
    val seed = (o["seed"] ?: "1").toLong()
    val out = o["out"]?.let { FileOutputStream(it).channel }
    val counter = AtomicInteger(0)
    val stats = Array(threads) { Stats() }
    val t0 = System.currentTimeMillis()
    val ts = (0 until threads).map { t ->
        thread {
            val sim = Sim(net, seed * 1000 + t)
            val rng = Rng(seed * 7919 + t * 104729 + 1)
            val solver = FlSolver(tables)
            val agent = Agent { real, p, cards, off, k ->
                // same Sim, same net: act directly on the live state
                real.evaluate(p, cards, off, k)
                // Explore widely on the early streets (so unusual lines get visited and
                // valued) but play the later streets nearly greedily (so the labels
                // reflect sensible continuations).
                val n = real.boards[p].count()
                val street = if (n == 0) 1 else (n - 5) / 2 + 2
                if (street <= 3 && rng.nextFloat() < epsilon) real.acts[rng.nextInt(real.nActs)]
                else pickSoftmax(real, rng, temp * STREET_TEMP[street], net == null)
            }
            val agents = arrayOf(agent, agent)
            val deck = IntArray(52) { it }
            val buf = ByteBuffer.allocate(REC * 10 * 4096).order(ByteOrder.LITTLE_ENDIAN)
            val feats = IntArray(64)
            val recPos = IntArray(16); val recPl = IntArray(16)
            val st = stats[t]
            while (counter.getAndIncrement() < hands) {
                rng.shuffle(deck)
                var fl0 = rng.nextFloat() < flProb
                var fl1 = rng.nextFloat() < flProb
                if (fl0 && fl1) { fl0 = false; fl1 = false }
                var nRec = 0
                HandRunner.play(sim, deck, rng.nextInt(2), fl0, fl1, solver, agents) { p ->
                    val n = sim.features(p, feats)
                    recPos[nRec] = buf.position(); recPl[nRec] = p; nRec++
                    for (j in 0 until SLOTS) buf.putShort((if (j < n) feats[j] else Feat.COUNT).toShort())
                    buf.putFloat(0f)
                }
                val r0 = sim.result0()
                for (j in 0 until nRec) buf.putFloat(recPos[j] + SLOTS * 2, if (recPl[j] == 0) r0 else -r0)
                st.add(sim, fl0, fl1)
                if (buf.remaining() < REC * 12) {
                    buf.flip()
                    if (out != null) synchronized(out) { out.write(buf) }
                    buf.clear()
                }
            }
            buf.flip()
            if (out != null) synchronized(out) { out.write(buf) }
        }
    }
    ts.forEach { it.join() }
    out?.close()
    val s = Stats()
    for (x in stats) s.merge(x)
    println("generated $hands hands in ${(System.currentTimeMillis() - t0) / 1000.0}s")
    s.print()
    o["tablesOut"]?.let { File(it).writeBytes(s.tables().toBytes()) }
}

fun pickSoftmax(sim: Sim, rng: Rng, temp: Float, random: Boolean): Int {
    val n = sim.nActs
    if (random) return sim.acts[rng.nextInt(n)]
    var best = 0
    for (i in 1 until n) if (sim.vals[i] > sim.vals[best]) best = i
    if (temp <= 0f) return sim.acts[best]
    val vmax = sim.vals[best]
    var sum = 0.0
    for (i in 0 until n) sum += Math.exp(((sim.vals[i] - vmax) / temp).toDouble())
    var u = rng.nextFloat() * sum
    for (i in 0 until n) {
        u -= Math.exp(((sim.vals[i] - vmax) / temp).toDouble())
        if (u <= 0) return sim.acts[i]
    }
    return sim.acts[best]
}

class Stats {
    var normal = 0L; var foul = 0L; var enter = 0L; var roy = 0L
    var flHands = 0L; var flScore = 0L; var flStay = 0L; var flRoy = 0L
    var vsFl = 0L; var vsFlFoul = 0L; var vsFlEnter = 0L
    val rows = Array(3) { ArrayList<Int>() }
    var rowHands = 0L; var rowFouls = 0L

    fun add(sim: Sim, fl0: Boolean, fl1: Boolean) {
        val f = sim.finals()
        val sc = Scoring.score(f[0], f[1])
        for (p in 0..1) {
            val me = f[p]
            val isFl = if (p == 0) fl0 else fl1
            val oppFl = if (p == 0) fl1 else fl0
            if (isFl) {
                flHands++; flScore += if (p == 0) sc else -sc
                if (me.fantasy) flStay++
                flRoy += me.royalties
            } else if (oppFl) {
                vsFl++; if (me.foul) vsFlFoul++; if (me.fantasy) vsFlEnter++
            } else {
                normal++; if (me.foul) foul++; if (me.fantasy) enter++; roy += me.royalties
            }
            if (!isFl) {
                rowHands++
                if (me.foul) rowFouls++
                else if (rows[0].size < 200_000) { rows[0].add(me.vTop); rows[1].add(me.vMid); rows[2].add(me.vBot) }
            }
        }
    }

    fun merge(o: Stats) {
        normal += o.normal; foul += o.foul; enter += o.enter; roy += o.roy
        flHands += o.flHands; flScore += o.flScore; flStay += o.flStay; flRoy += o.flRoy
        vsFl += o.vsFl; vsFlFoul += o.vsFlFoul; vsFlEnter += o.vsFlEnter
        for (r in 0..2) rows[r].addAll(o.rows[r])
        rowHands += o.rowHands; rowFouls += o.rowFouls
    }

    fun tables(): RowTables {
        // thin to at most 20k values per row
        val step = maxOf(1, rows[0].size / 20_000)
        return RowTables(
            rowFouls.toFloat() / maxOf(1, rowHands),
            Array(3) { r -> rows[r].sorted().filterIndexed { i, _ -> i % step == 0 }.toIntArray() },
        )
    }

    fun print() {
        if (normal > 0) println(
            "normal vs normal: foul %.3f  fantasy %.3f  royalties %.2f".format(
                foul.toDouble() / normal, enter.toDouble() / normal, roy.toDouble() / normal))
        if (flHands > 0) {
            val g = flScore.toDouble() / flHands
            val stay = flStay.toDouble() / flHands
            val pe = if (normal > 0) enter.toDouble() / normal else 0.0
            println("fantasy vs normal: score %.2f  stay %.3f  royalties %.2f  => fantasy value %.2f".format(
                g, stay, flRoy.toDouble() / flHands, g / (1 - stay + pe)))
            println("normal facing fantasy: foul %.3f  fantasy %.3f".format(
                vsFlFoul.toDouble() / vsFl, vsFlEnter.toDouble() / vsFl))
        }
    }
}

/**
 * Head-to-head match. Every deal is played twice with seats swapped so card
 * luck largely cancels. A side is "net" (greedy on the network) or
 * "search:<ms>:<seeds>".
 */
fun match(o: Map<String, String>) {
    val tables = loadTables(o["tables"])
    val netA = loadNet(o["a"])
    val netB = loadNet(o["b"])
    val modeA = o["modeA"] ?: "net"
    val modeB = o["modeB"] ?: "net"
    val deals = o["deals"]!!.toInt()
    val threads = (o["threads"] ?: "4").toInt()
    val seed = (o["seed"] ?: "5").toLong()
    val flProb = (o["flprob"] ?: "0.1").toFloat()
    val usesSearch = modeA != "net" || modeB != "net"
    val outer = if (usesSearch) 1 else threads
    val counter = AtomicInteger(0)
    val sums = DoubleArray(outer); val sqs = DoubleArray(outer); val ns = IntArray(outer)
    val foulA = IntArray(outer); val foulB = IntArray(outer)
    val flA = IntArray(outer); val royA = IntArray(outer)

    fun agent(mode: String, net: Net?, t: Int): Agent {
        if (mode == "net") return NetAgent(net, 0f, 17L + t)
        val parts = mode.split(":")
        val s = Searcher(net!!, tables, threads)
        parts.getOrNull(3)?.let { s.maxCandidates = it.toInt() }
        return SearchAgent(s, parts[1].toLong(), parts[2].toInt())
    }
    val t0 = System.currentTimeMillis()
    val ts = (0 until outer).map { t ->
        thread {
            val a = agent(modeA, netA, t)
            val b = agent(modeB, netB, t)
            val sim = Sim(null, 3)
            val solver = FlSolver(tables)
            val rng = Rng(seed * 31 + t)
            val deck = IntArray(52) { it }
            while (true) {
                val d = counter.getAndIncrement()
                if (d >= deals) break
                rng.shuffle(deck)
                var fl0 = rng.nextFloat() < flProb
                var fl1 = rng.nextFloat() < flProb
                if (fl0 && fl1) { fl0 = false; fl1 = false }
                val first = rng.nextInt(2)
                // A in seat 0, then A in seat 1 with the same cards
                HandRunner.play(sim, deck, first, fl0, fl1, solver, arrayOf(a, b))
                val r1 = sim.result0()
                if (sim.finals()[0].foul) foulA[t]++
                if (sim.finals()[1].foul) foulB[t]++
                if (!fl0) { if (sim.finals()[0].fantasy) flA[t]++; royA[t] += sim.finals()[0].royalties }
                HandRunner.play(sim, deck, first, fl0, fl1, solver, arrayOf(b, a))
                val r2 = -sim.result0()
                if (sim.finals()[1].foul) foulA[t]++
                if (sim.finals()[0].foul) foulB[t]++
                val x = (r1 + r2) / 2.0
                sums[t] += x; sqs[t] += x * x; ns[t]++
                if (usesSearch && ns[t] % 20 == 0) report(sums, sqs, ns, t0)
            }
        }
    }
    ts.forEach { it.join() }
    report(sums, sqs, ns, t0)
    val n = ns.sum()
    println("foul rate A %.3f  B %.3f   A (seat 0, not in FL): fantasy %.3f royalties %.2f".format(
        foulA.sum() / (2.0 * n), foulB.sum() / (2.0 * n), flA.sum() / (n * (1.0 - flProb)), royA.sum() / (n * (1.0 - flProb))))
}

fun report(sums: DoubleArray, sqs: DoubleArray, ns: IntArray, t0: Long) {
    val n = ns.sum()
    val m = sums.sum() / n
    val se = Math.sqrt((sqs.sum() / n - m * m) / n)
    println("A vs B after $n deals: %+.3f +- %.3f points/hand  (%.0fs)".format(m, se, (System.currentTimeMillis() - t0) / 1000.0))
}

fun bench(o: Map<String, String>) {
    loadNet(o["net"])?.let { net ->
        val sim = Sim(net, 1)
        val rng = Rng(9)
        val deck = IntArray(52) { it }
        for (rep in 0 until 5) {
            val t0 = System.nanoTime()
            var evals = 0L
            for (i in 0 until 3000) {
                rng.shuffle(deck)
                sim.reset()
                var pos = 0
                for (street in 1..5) for (p in 0..1) {
                    val k = if (street == 1) 5 else 3
                    sim.chooseAndApply(p, deck, pos, k, 0f)
                    evals += sim.nActs
                    pos += k
                }
            }
            val dt = System.nanoTime() - t0
            println("net: %.2f us/eval, %.2f ms/hand".format(dt / 1e3 / evals, dt / 1e6 / 3000))
        }
        return
    }
    val tables = loadTables(o["tables"])
    val solver = FlSolver(tables)
    val rng = Rng(5)
    val deck = IntArray(52) { it }
    val b = Board()
    val hand = IntArray(14)
    for (rep in 0 until 3) {
        val t0 = System.nanoTime()
        var sum = 0f
        for (i in 0 until 200) {
            rng.shuffle(deck)
            System.arraycopy(deck, 0, hand, 0, 14)
            solver.solve(hand, b)
            sum += solver.lastValue
            if (rep == 0 && i < 5) println(hand.joinToString(" ") { Cards.str(it) } + "  ->  $b   ev=${solver.lastValue}")
        }
        println("fl solve: %.2f ms  avg ev %.2f".format((System.nanoTime() - t0) / 200e6, sum / 200))
    }
}


/** Prints a few hands of the search player against itself, move by move. */
fun show(o: Map<String, String>) {
    val net = loadNet(o["net"])!!
    val tables = loadTables(o["tables"])
    val searcher = Searcher(net, tables, (o["threads"] ?: "4").toInt())
    val agent = SearchAgent(searcher, 100000, (o["seeds"] ?: "128").toInt())
    val sim = Sim(null, 1)
    val rng = Rng((o["seed"] ?: "1").toLong())
    val deck = IntArray(52) { it }
    repeat((o["hands"] ?: "3").toInt()) {
        rng.shuffle(deck)
        println("---- new hand")
        HandRunner.play(sim, deck, 0, false, false, FlSolver(tables), arrayOf(agent, agent)) { p ->
            println("P$p: ${sim.boards[p]}")
        }
        val f = sim.finals()
        println("result for P0: ${Scoring.score(f[0], f[1])}  fouls ${f[0].foul}/${f[1].foul}  royalties ${f[0].royalties}/${f[1].royalties}  fantasy ${f[0].fantasy}/${f[1].fantasy}")
    }
    searcher.shutdown()
}


/** Generates training puzzles and prints them with timing, to tune the generator. */
fun puzzles(o: Map<String, String>) {
    val net = loadNet(o["net"])!!
    val gen = PuzzleGenerator(net, loadTables(o["tables"]), (o["threads"] ?: "4").toInt(), (o["seed"] ?: "1").toLong())
    o["deepSeeds"]?.let { gen.deepSeeds = it.toInt() }
    o["lineSeeds"]?.let { gen.lineSeeds = it.toInt() }
    val t0 = System.currentTimeMillis()
    repeat((o["count"] ?: "5").toInt()) { i ->
        val p = gen.next()!!
        println("---- puzzle ${i + 1} (street ${p.street}, ${(System.currentTimeMillis() - t0) / 1000}s elapsed)")
        println("hero ${p.hero}   opp ${p.opponent}")
        println("dealt ${p.dealt.joinToString(" ") { Cards.str(it) }}   accepted ${p.accepted.size}  gap %.2f".format(p.gap))
        for (j in 0 until minOf(4, p.actions.size)) {
            val a = p.actions[j]
            val d = p.dealt.indices.joinToString(" ") { c -> Cards.str(p.dealt[c]) + ">" + "TMBx"[Actions.dest(a, c)] }
            println("   %-22s %+.2f  (%d rollouts)".format(d, p.values[j], p.rollouts[j]))
        }
        if (o["all"] != null) for (a in p.actions) try { gen.explain(p, a) } catch (e: Throwable) { println("FAILED for action $a: $e"); e.printStackTrace(System.out); break }
        val worst = p.actions.last()
        for (other in listOf(p.best, p.runnerUp, worst).distinct()) {
            val e = gen.explain(p, other)
            println("  -- vs " + (if (other == p.best) "runner-up (answered correctly)" else if (other == worst) "worst move" else "runner-up as your move"))
            if (other == p.best) e.plan.forEach { println("     plan: $it") }
            e.reasons.forEach { println("     why:  $it") }
            println("     " + e.table.joinToString("  ") { "${it.first} ${it.second}/${it.third}" })
        }
    }
    gen.shutdown()
}
