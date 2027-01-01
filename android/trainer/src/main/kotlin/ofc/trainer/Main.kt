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
        "regret" -> regret(opts)
        "quality" -> quality(opts)
        "agree" -> agree(opts)
        "sgen" -> sgen(opts)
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
        val s = searcherFor(mode, net!!, tables, threads)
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


/**
 * How much does the network give up on the second-to-last move of a hand
 * (first player's final street), where the exact answer can be computed?
 */
fun regret(o: Map<String, String>) {
    val net = loadNet(o["net"])!!
    val sim = Sim(net, 1)
    val rng = Rng((o["seed"] ?: "1").toLong())
    val deck = IntArray(52) { it }
    val tail = TailSolver()
    val n = (o["count"] ?: "2000").toInt()
    var sum = 0.0; var wrong = 0; var big = 0
    repeat(n) {
        rng.shuffle(deck)
        sim.reset()
        var pos = 0
        // both players follow the network up to the first player's last street
        for (street in 1..4) for (p in 0..1) {
            val k = if (street == 1) 5 else 3
            sim.chooseAndApply(p, deck, pos, k, 0f)
            pos += k
        }
        // player 0 to make the second-to-last move with deck[pos..pos+3); player 1 draws from the rest
        // (cards unseen by player 0: everything not on the boards, in its discards or in its hand)
        val best = sim.evaluate(0, deck, pos, 3)
        val netAction = sim.acts[best]
        var bestV = Double.NEGATIVE_INFINITY; var netV = 0.0
        val b = sim.boards[0]
        for (a in Actions.STREET) {
            if (!Actions.isLegal(a, b)) continue
            for (c in 0 until 3) { val d = Actions.dest(a, c); if (d != Actions.DISCARD) b.add(d, deck[pos + c]) }
            val v = tail.value(sim, 1, deck, pos + 3, 52)
            for (c in 2 downTo 0) { val d = Actions.dest(a, c); if (d != Actions.DISCARD) b.removeLast(d) }
            if (v > bestV) bestV = v
            if (a == netAction) netV = v
        }
        val r = bestV - netV
        sum += r
        if (r > 1e-6) wrong++
        if (r > 0.5) big++
    }
    println("second-to-last move, network vs exact over $n positions: average loss %.3f pts, not optimal %.1f%%, loses more than 0.5 pts %.1f%%"
        .format(sum / n, 100.0 * wrong / n, 100.0 * big / n))
}


/** Builds a searcher from "search:<ms>:<seeds>[:flag=value,...]", e.g. search:100000:256:tail=0,nested=8. */
fun searcherFor(mode: String, net: Net, tables: RowTables, threads: Int): Searcher {
    val s = Searcher(net, tables, threads)
    mode.split(":").getOrNull(3)?.split(",")?.forEach { kv ->
        val (key, v) = kv.split("=")
        when (key) {
            "cands" -> s.maxCandidates = v.toInt()
            "margin" -> s.priorMargin = v.toFloat()
            "z" -> s.eliminationZ = v.toDouble()
            "tail" -> s.exactTail = v != "0"
            "exact" -> s.exactFinal = v != "0"
            "nested" -> s.nested = v.toInt()
            "nk" -> s.nestedCandidates = v.toInt()
            "prior" -> s.nestedPrior = v.toFloat()
            else -> error("unknown search flag $key")
        }
    }
    return s
}

/**
 * Decision quality of search configurations. Positions are taken from hands
 * played by a quick search; each is analysed deeply once (the reference), and
 * every configuration is charged the reference value it gives up with the
 * move it picks. Far less noisy than playing matches.
 */
fun quality(o: Map<String, String>) {
    val net = loadNet(o["net"])!!
    val tables = loadTables(o["tables"])
    val threads = (o["threads"] ?: "4").toInt()
    val count = (o["count"] ?: "200").toInt()
    val refMode = o["ref"] ?: "search:120000:2000:cands=10,margin=8,z=4"
    val modes = o["configs"]!!.split(";")
    val ref = searcherFor(refMode, net, tables, threads)
    val cfg = modes.map { searcherFor(it, net, tables, threads) }
    val line = Searcher(net, tables, threads)
    val rng = Rng((o["seed"] ?: "1").toLong())
    val deck = IntArray(52) { it }
    val sim = Sim(net, 3)
    val sum = DoubleArray(cfg.size); val sq = DoubleArray(cfg.size)
    val wrong = IntArray(cfg.size); val seeds = LongArray(cfg.size)
    val t0 = System.currentTimeMillis()
    var done = 0
    while (done < count) {
        rng.shuffle(deck)
        sim.reset()
        val hero = rng.nextInt(2)
        val street = 1 + rng.nextInt(4)
        var pos = 0
        outer@ for (st in 1..5) {
            val k = if (st == 1) 5 else 3
            for (p in 0..1) {
                if (p == hero && st == street) {
                    val r = ref.search(sim, p, deck, pos, k, refMode.split(":")[1].toLong(), refMode.split(":")[2].toInt())
                    for (c in cfg.indices) {
                        val parts = modes[c].split(":")
                        val res = cfg[c].search(sim, p, deck, pos, k, parts[1].toLong(), parts[2].toInt())
                        val loss = (r.values[0] - r.valueOf(res.best)).toDouble()
                        sum[c] += loss; sq[c] += loss * loss
                        if (res.best != r.best) wrong[c]++
                        seeds[c] += res.rollouts[0]
                    }
                    done++
                    break@outer
                }
                sim.apply(p, line.search(sim, p, deck, pos, k, 20_000, 64).best, deck, pos, k)
                pos += k
            }
        }
        if (done % 20 == 0 || done == count) {
            println("after $done positions (${(System.currentTimeMillis() - t0) / 1000}s)")
            for (c in cfg.indices) {
                val m = sum[c] / done
                val se = Math.sqrt(maxOf(sq[c] / done - m * m, 0.0) / done)
                println("  %-44s loss %.3f +- %.3f  differs %4.1f%%  playouts %d".format(modes[c], m, se, 100.0 * wrong[c] / done, seeds[c] / done))
            }
        }
    }
    System.exit(0)
}


/**
 * Do two deep analyses of the same positions pick the same move? Counts the
 * positions where each is confident (3 standard errors) that its own choice
 * beats the other's: real differences between the two models, not noise.
 */
fun agree(o: Map<String, String>) {
    val net = loadNet(o["net"])!!
    val tables = loadTables(o["tables"])
    val threads = (o["threads"] ?: "4").toInt()
    val count = (o["count"] ?: "60").toInt()
    val modeA = o["a"]!!; val modeB = o["b"]!!
    val a = searcherFor(modeA, net, tables, threads)
    val b = searcherFor(modeB, net, tables, threads)
    val line = Searcher(net, tables, threads)
    val rng = Rng((o["seed"] ?: "1").toLong())
    val deck = IntArray(52) { it }
    val sim = Sim(net, 3)
    var differ = 0; var real = 0; var gapA = 0.0; var gapB = 0.0
    val t0 = System.currentTimeMillis()
    for (done in 1..count) {
        rng.shuffle(deck)
        sim.reset()
        val hero = rng.nextInt(2)
        val street = 1 + rng.nextInt(3)
        var pos = 0
        outer@ for (st in 1..5) {
            val k = if (st == 1) 5 else 3
            for (p in 0..1) {
                if (p == hero && st == street) {
                    val ra = a.search(sim, p, deck, pos, k, modeA.split(":")[1].toLong(), modeA.split(":")[2].toInt(), -1)
                    // each analysis must also roll out the other's choice to the end
                    val rb = b.search(sim, p, deck, pos, k, modeB.split(":")[1].toLong(), modeB.split(":")[2].toInt(), ra.best)
                    if (ra.best != rb.best) {
                        differ++
                        val ra2 = a.search(sim, p, deck, pos, k, modeA.split(":")[1].toLong(), modeA.split(":")[2].toInt(), rb.best)
                        val ia = ra2.actions.indexOf(rb.best); val ib = rb.actions.indexOf(ra.best)
                        val ga = ra2.values[0] - ra2.values[ia]; val gb = rb.values[0] - rb.values[ib]
                        val sure = ra2.best == ra.best && ga > 3 * ra2.deficitSe[ia] && gb > 3 * rb.deficitSe[ib]
                        if (sure) { real++; gapA += ga; gapB += gb }
                        println("  street $st: A prefers its move by %.2f (se %.2f), B prefers its move by %.2f (se %.2f)%s"
                            .format(ga, ra2.deficitSe[ia], gb, rb.deficitSe[ib], if (sure) "  <- real" else ""))
                    }
                    break@outer
                }
                sim.apply(p, line.search(sim, p, deck, pos, k, 20_000, 64).best, deck, pos, k)
                pos += k
            }
        }
        if (done % 10 == 0 || done == count) println("after $done positions (${(System.currentTimeMillis() - t0) / 1000}s): different choice $differ, real disagreement $real" +
            (if (real > 0) ", average preference A %.2f B %.2f".format(gapA / real, gapB / real) else ""))
    }
    System.exit(0)
}


/** Bytes per search-labelled record: features, search value, decision id, playouts. */
const val SREC = SLOTS * 2 + 12

/**
 * Data generation from search. Every move of every hand is chosen by the
 * search; for each decision, every candidate the search played out is
 * written as one record: the position after that move and the search's value
 * for it. Candidates of one decision share an id and were valued on the same
 * deals, so the differences between them are far less noisy than hand results.
 */
fun sgen(o: Map<String, String>) {
    val net = loadNet(o["net"])!!
    val tables = loadTables(o["tables"])
    val hands = o["hands"]!!.toInt()
    val seeds = (o["seeds"] ?: "32").toInt()
    val flProb = (o["flprob"] ?: "0.08").toFloat()
    val explore = (o["explore"] ?: "0.15").toFloat()
    val exactFrom = (o["exactFrom"] ?: "3").toInt()
    val threads = (o["threads"] ?: "4").toInt()
    val seed = (o["seed"] ?: "1").toLong()
    val out = FileOutputStream(o["out"]!!).channel
    val counter = AtomicInteger(0)
    val stats = Array(threads) { Stats() }
    val groups = LongArray(threads); val records = LongArray(threads)
    val t0 = System.currentTimeMillis()
    val ts = (0 until threads).map { t ->
        thread {
            val sim = Sim(net, seed * 1000 + t)
            val view = Sim(net, seed * 1000 + t + 500)
            val after = Sim(net, seed * 1000 + t + 600)
            val rng = Rng(seed * 7919 + t * 104729 + 1)
            val solver = FlSolver(tables)
            val searcher = Searcher(net, tables, 1).apply {
                maxCandidates = (o["cands"] ?: "6").toInt()
                priorMargin = (o["margin"] ?: "4").toFloat()
                eliminationZ = 1e9 // every candidate is played on every deal
                flSamples = 24
            }
            val buf = ByteBuffer.allocate(SREC * 4096).order(ByteOrder.LITTLE_ENDIAN)
            val feats = IntArray(64)
            var gid = t shl 27
            val agent = Agent { real, p, cards, off, k ->
                val n = real.boards[p].count()
                val street = if (n == 0) 1 else (n - 5) / 2 + 2
                searcher.exactTail = street >= exactFrom
                searcher.exactFinal = street >= exactFrom
                val res = searcher.search(real, p, cards, off, k, 600_000, seeds)
                var nc = 0
                while (nc < res.actions.size && nc < 12 && res.rollouts[nc] > 0) nc++
                view.copyViewFrom(real, p)
                gid++
                for (i in 0 until nc) {
                    after.copyFrom(view)
                    after.apply(p, res.actions[i], cards, off, k)
                    val nf = after.features(p, feats)
                    for (j in 0 until SLOTS) buf.putShort((if (j < nf) feats[j] else Feat.COUNT).toShort())
                    buf.putFloat(res.values[i]); buf.putInt(gid); buf.putFloat(res.rollouts[i].toFloat())
                }
                groups[t]++; records[t] += nc
                if (buf.remaining() < SREC * 16) { buf.flip(); synchronized(out) { out.write(buf) }; buf.clear() }
                // Mostly the search's choice; sometimes a near-best alternative, to widen the positions seen.
                var pick = 0
                if (nc > 1 && rng.nextFloat() < explore) {
                    var sum = 0.0
                    for (i in 0 until nc) sum += Math.exp((res.values[i] - res.values[0]).toDouble())
                    var u = rng.nextFloat() * sum
                    for (i in 0 until nc) { u -= Math.exp((res.values[i] - res.values[0]).toDouble()); if (u <= 0) { pick = i; break } }
                }
                res.actions[pick]
            }
            val agents = arrayOf(agent, agent)
            val deck = IntArray(52) { it }
            val st = stats[t]
            while (true) {
                val h = counter.getAndIncrement()
                if (h >= hands) break
                rng.shuffle(deck)
                var fl0 = rng.nextFloat() < flProb
                var fl1 = rng.nextFloat() < flProb
                if (fl0 && fl1) { fl0 = false; fl1 = false }
                HandRunner.play(sim, deck, rng.nextInt(2), fl0, fl1, solver, agents)
                st.add(sim, fl0, fl1)
                if (t == 0 && h % 2000 < threads) println("hand $h (${(System.currentTimeMillis() - t0) / 1000}s)")
            }
            buf.flip()
            synchronized(out) { out.write(buf) }
            searcher.shutdown()
        }
    }
    ts.forEach { it.join() }
    out.close()
    val s = Stats()
    for (x in stats) s.merge(x)
    println("generated $hands hands, ${groups.sum()} decisions, ${records.sum()} records in ${(System.currentTimeMillis() - t0) / 1000.0}s")
    s.print()
}
