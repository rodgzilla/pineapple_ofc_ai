package ofc.app

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ofc.engine.Actions
import ofc.engine.Board
import ofc.engine.Cards
import ofc.engine.Game
import ofc.engine.Net
import ofc.engine.Puzzle
import ofc.engine.PuzzleGenerator
import ofc.engine.RowTables
import ofc.engine.Rules
import ofc.engine.Searcher
import ofc.engine.Showdown
import java.util.concurrent.Executors

enum class Phase { LOADING, HUMAN, REVIEW, AI, SHOWDOWN }

data class Settings(
    val thinkMs: Int = 2000,
    val coach: Boolean = true,
    val fourColor: Boolean = true,
)

/** Verdict on the human's last move. */
data class Feedback(
    /** Expected points given up versus the engine's choice (0 = same move). */
    val loss: Float,
    val agrees: Boolean,
    /** The engine's preferred move in words, when it differs. */
    val better: String,
)

enum class TrainStage { SETUP, LOADING, PUZZLE, ANSWER, SUMMARY, CLOSING }

/** One line of the solution shown after answering a puzzle. */
data class MoveLine(val text: String, val value: Float, val accepted: Boolean, val yours: Boolean)

data class TrainingUi(
    val stage: TrainStage = TrainStage.SETUP,
    val total: Int = 10,
    /** Puzzles prepared so far (while loading). */
    val ready: Int = 0,
    /** Index of the puzzle on screen. */
    val index: Int = 0,
    val solved: Int = 0,
    val lossSum: Float = 0f,
    val street: Int = 1,
    val correct: Boolean = false,
    val loss: Float = 0f,
    val lines: List<MoveLine> = emptyList(),
    /** Generated explanation; empty while it is still being worked out. */
    val plan: List<String> = emptyList(),
    val reasons: List<String> = emptyList(),
    /** Label, best move's figure, compared move's figure. */
    val table: List<Triple<String, String, String>> = emptyList(),
    /** What the best move is compared with: "Yours" or "Runner-up". */
    val comparedWith: String = "",
    /** The move values were computed exactly rather than estimated from playouts. */
    val exact: Boolean = false,
)

data class UiState(
    val phase: Phase = Phase.LOADING,
    val handNumber: Int = 0,
    val total: Int = 0,
    val street: Int = 1,
    val humanFirst: Boolean = true,
    val humanRows: List<List<Int>> = EMPTY_ROWS,
    val aiRows: List<List<Int>> = EMPTY_ROWS,
    /** The AI is in fantasyland: its board stays face down until showdown. */
    val aiHidden: Boolean = false,
    val humanFantasy: Boolean = false,
    val aiFantasy: Boolean = false,
    /** Cards dealt to the human this turn, in display order. */
    val dealt: List<Int> = emptyList(),
    /** Where each dealt card is tentatively placed: row 0..2, or -1 while still in hand. */
    val dests: List<Int> = emptyList(),
    val selected: Int = -1,
    /** Cards the AI placed on its last move. */
    val aiNew: Set<Int> = emptySet(),
    val showdown: Showdown? = null,
    val feedback: Feedback? = null,
    /** Expected points given up so far this hand / this session (coach mode). */
    val handLoss: Float = 0f,
    val sessionLoss: Float = 0f,
    val hintBusy: Boolean = false,
    val settings: Settings = Settings(),
    /** Non-null while the puzzle training mode is open. */
    val training: TrainingUi? = null,
) {
    val placedCount get() = dests.count { it >= 0 }
    val needed get() = when (dealt.size) { 5 -> 5; 3 -> 2; else -> dealt.size - 1 }
    val canConfirm get() = phase == Phase.HUMAN && dealt.isNotEmpty() && placedCount == needed

    companion object {
        val EMPTY_ROWS = listOf(emptyList<Int>(), emptyList(), emptyList())
    }
}

class GameViewModel(app: Application) : AndroidViewModel(app) {
    private val engine = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ofc-engine").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val prefs = app.getSharedPreferences("ofc", Context.MODE_PRIVATE)

    private lateinit var game: Game
    private lateinit var searcher: Searcher
    private lateinit var net: Net
    private lateinit var tables: RowTables
    private var threads = 2
    private var generator: PuzzleGenerator? = null
    @Volatile
    private var puzzles: List<Puzzle> = emptyList()

    private val _state = MutableStateFlow(UiState(settings = loadSettings()))
    val state: StateFlow<UiState> = _state

    private var handLoss = 0f
    private var sessionLoss = 0f

    init {
        viewModelScope.launch(engine) {
            val assets = getApplication<Application>().assets
            net = assets.open("net.bin").use { Net.load(it) }
            tables = assets.open("tables.bin").use { RowTables.load(it) }
            Rules.fantasyValue = assets.open("fantasy_value.txt").use { it.readBytes().decodeToString().trim().toFloat() }
            threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 8)
            searcher = Searcher(net, tables, threads)
            game = Game(net, tables, System.nanoTime())
            game.restore(
                prefs.getInt("hand", 0), prefs.getInt("total", 0),
                prefs.getBoolean("flHuman", false), prefs.getBoolean("flAi", false),
            )
            startHand()
        }
    }

    override fun onCleared() {
        generator?.let { it.cancelled = true; it.shutdown() }
        if (::searcher.isInitialized) searcher.shutdown()
        engine.close()
    }

    // ---- UI events (main thread) ----

    fun tapDealt(i: Int) = _state.update { s ->
        if (s.phase != Phase.HUMAN || i !in s.dealt.indices) s
        else if (s.dests[i] >= 0) s.copy(dests = s.dests.set(i, -1), selected = i)
        else s.copy(selected = if (s.selected == i) -1 else i)
    }

    fun tapRow(row: Int) = _state.update { s ->
        val i = s.selected
        if (s.phase != Phase.HUMAN || i < 0 || s.dests[i] >= 0) return@update s
        if (s.placedCount >= s.needed) return@update s
        val used = s.humanRows[row].size + s.dests.count { it == row }
        if (used >= Board.CAP[row]) return@update s
        val dests = s.dests.set(i, row)
        // move the selection to the next card still in hand
        val next = if (dests.count { it >= 0 } >= s.needed) -1
        else (1..s.dealt.size).map { (i + it) % s.dealt.size }.firstOrNull { dests[it] < 0 } ?: -1
        s.copy(dests = dests, selected = next)
    }

    fun resetPlacement() = _state.update { s ->
        if (s.phase != Phase.HUMAN) s
        else s.copy(dests = List(s.dealt.size) { -1 }, selected = if (s.dealt.isEmpty()) -1 else 0)
    }

    /** Re-orders a fantasyland hand by rank or by suit. */
    fun sortDealt(bySuit: Boolean) = _state.update { s ->
        if (s.phase != Phase.HUMAN) return@update s
        val order = s.dealt.indices.sortedWith(
            if (bySuit) compareBy<Int> { Cards.suit(s.dealt[it]) }.thenByDescending { Cards.rank(s.dealt[it]) }
            else compareByDescending<Int> { Cards.rank(s.dealt[it]) }.thenBy { Cards.suit(s.dealt[it]) }
        )
        s.copy(
            dealt = order.map { s.dealt[it] }, dests = order.map { s.dests[it] },
            selected = order.indexOf(s.selected),
        )
    }

    fun confirm() {
        val s = _state.value
        if (!s.canConfirm) return
        if (s.training != null) { answerPuzzle(s); return }
        val cards = s.dealt
        val dests = s.dests.map { if (it < 0) Actions.DISCARD else it }
        val coach = s.settings.coach
        _state.update { it.copy(phase = if (coach) Phase.REVIEW else Phase.AI, selected = -1) }
        viewModelScope.launch(engine) {
            // the engine keeps the cards in deal order; the UI may have re-sorted them
            val engineDests = IntArray(cards.size) { i -> dests[cards.indexOf(game.dealt[i])] }
            var fb: Feedback? = null
            if (coach) {
                fb = review(engineDests)
                handLoss += fb.loss
                sessionLoss += fb.loss
            }
            game.humanMove(engineDests)
            publish(feedback = fb)
            runAi()
        }
    }

    fun hint() {
        val s = _state.value
        if (s.phase != Phase.HUMAN || s.hintBusy || s.training != null) return
        val cards = s.dealt
        _state.update { it.copy(hintBusy = true) }
        viewModelScope.launch(engine) {
            val best: IntArray = if (cards.size == Rules.FANTASY_CARDS) {
                game.solveHumanFantasy().first
            } else {
                val a = game.analyzeHuman(searcher, _state.value.settings.thinkMs.toLong()).best
                IntArray(cards.size) { Actions.dest(a, it) }
            }
            val engineCards = game.dealt
            _state.update { st ->
                if (st.phase != Phase.HUMAN || st.dealt != cards) st.copy(hintBusy = false)
                else st.copy(
                    hintBusy = false, selected = -1,
                    dests = cards.map { c -> best[engineCards.indexOf(c)].let { d -> if (d == Actions.DISCARD) -1 else d } },
                )
            }
        }
    }

    fun nextHand() {
        if (_state.value.phase != Phase.SHOWDOWN) return
        _state.update { it.copy(phase = Phase.AI) }
        viewModelScope.launch(engine) { startHand() }
    }

    fun newMatch() {
        viewModelScope.launch(engine) {
            game.restore(0, 0, humanFantasy = false, aiFantasy = false)
            sessionLoss = 0f
            startHand()
        }
    }

    fun updateSettings(settings: Settings) {
        _state.update { it.copy(settings = settings) }
        prefs.edit()
            .putInt("thinkMs", settings.thinkMs)
            .putBoolean("coach", settings.coach)
            .putBoolean("fourColor", settings.fourColor)
            .apply()
    }

    // ---- puzzle training ----

    /** Opens the training setup. Only while the match is idle (your turn or showdown). */
    fun openTraining() = _state.update { s ->
        if (s.training != null || (s.phase != Phase.HUMAN && s.phase != Phase.SHOWDOWN)) s
        else s.copy(training = TrainingUi())
    }

    /** Prepares [count] puzzles up front, then shows the first. */
    fun startTraining(count: Int) {
        val t = _state.value.training ?: return
        if (t.stage != TrainStage.SETUP && t.stage != TrainStage.SUMMARY) return
        _state.update { it.copy(training = TrainingUi(TrainStage.LOADING, total = count)) }
        viewModelScope.launch(engine) {
            val gen = generator ?: PuzzleGenerator(net, tables, threads, System.nanoTime()).also { generator = it }
            gen.cancelled = false
            val list = ArrayList<Puzzle>()
            while (list.size < count) {
                list.add(gen.next() ?: break)
                _state.update { s -> s.copy(training = s.training?.copy(ready = list.size)) }
            }
            if (gen.cancelled || list.size < count) return@launch
            puzzles = list
            showPuzzle(0, TrainingUi(TrainStage.PUZZLE, total = count))
        }
    }

    fun nextPuzzle() {
        val t = _state.value.training ?: return
        if (t.stage != TrainStage.ANSWER) return
        if (t.index + 1 >= t.total) _state.update { it.copy(training = t.copy(stage = TrainStage.SUMMARY)) }
        else showPuzzle(t.index + 1, t)
    }

    /** Leaves training (cancelling any preparation) and returns to the match. */
    fun closeTraining() {
        if (_state.value.training == null) return
        generator?.cancelled = true
        _state.update { it.copy(training = it.training?.copy(stage = TrainStage.CLOSING)) }
        viewModelScope.launch(engine) {
            _state.update { it.copy(training = null) }
            publish()
        }
    }

    private fun showPuzzle(i: Int, t: TrainingUi) {
        val p = puzzles[i]
        _state.update { s ->
            s.copy(
                phase = Phase.HUMAN,
                humanRows = rows(p.hero), aiRows = rows(p.opponent),
                aiHidden = false, humanFantasy = false, aiFantasy = false,
                humanFirst = p.heroFirst, street = p.street,
                dealt = p.dealt.toList(), dests = List(p.dealt.size) { -1 }, selected = 0,
                aiNew = emptySet(), showdown = null, feedback = null, hintBusy = false,
                training = t.copy(stage = TrainStage.PUZZLE, index = i, street = p.street, lines = emptyList(), plan = emptyList(), reasons = emptyList(), table = emptyList()),
            )
        }
    }

    private fun answerPuzzle(s: UiState) {
        val t = s.training ?: return
        if (t.stage != TrainStage.PUZZLE) return
        val p = puzzles[t.index]
        val chosen = Actions.of(IntArray(p.dealt.size) { if (s.dests[it] < 0) Actions.DISCARD else s.dests[it] })
        val correct = chosen in p.accepted
        val loss = p.lossOf(chosen)
        val shown = (0 until minOf(3, p.actions.size)).toMutableList()
        val mine = p.actions.indexOf(chosen)
        if (mine >= 0 && mine !in shown) shown.add(mine)
        val lines = shown.map { i ->
            val a = p.actions[i]
            MoveLine(
                describe(p.dealt, IntArray(p.dealt.size) { Actions.dest(a, it) }),
                p.values[i], a in p.accepted, a == chosen,
            )
        }
        _state.update {
            it.copy(
                phase = Phase.REVIEW, selected = -1,
                training = t.copy(
                    stage = TrainStage.ANSWER, correct = correct, loss = loss, lines = lines,
                    solved = t.solved + if (correct) 1 else 0, lossSum = t.lossSum + loss,
                    plan = emptyList(), reasons = emptyList(), table = emptyList(),
                    comparedWith = if (correct) "Runner-up" else "Yours", exact = p.exact,
                ),
            )
        }
        // Usually instant (profiled while the set was prepared); an unexpected move takes a moment.
        val index = t.index
        viewModelScope.launch(engine) {
            val e = try { generator?.explain(p, chosen) } catch (ex: Exception) { null }
            _state.update { st ->
                val cur = st.training
                if (cur == null || cur.stage != TrainStage.ANSWER || cur.index != index) st
                else if (e == null) st.copy(training = cur.copy(plan = listOf("No explanation is available for this position.")))
                else st.copy(training = cur.copy(plan = e.plan, reasons = e.reasons, table = e.table))
            }
        }
    }

    // ---- engine thread ----

    private fun startHand() {
        game.startHand()
        handLoss = 0f
        publish()
        runAi()
    }

    private fun runAi() {
        while (!game.handOver && game.toAct == Game.AI) {
            publish(phase = Phase.AI, keepFeedback = true)
            game.aiMove(searcher, _state.value.settings.thinkMs.toLong())
        }
        if (game.handOver) saveMatch()
        publish(keepFeedback = true)
    }

    private fun review(dests: IntArray): Feedback {
        val cards = game.dealt
        if (cards.size == Rules.FANTASY_CARDS) {
            val (best, bestValue) = game.solveHumanFantasy()
            val value = game.fantasyValueOf(dests)
            if (value.isNaN()) return Feedback(bestValue + 6f, false, describe(cards, best))
            val loss = (bestValue - value).coerceAtLeast(0f)
            return Feedback(loss, loss < 0.05f, describe(cards, best))
        }
        val chosen = Actions.of(dests)
        val budget = _state.value.settings.thinkMs.toLong().coerceAtMost(3000)
        val res = game.analyzeHuman(searcher, budget, chosen)
        if (res.best == chosen) return Feedback(0f, true, "")
        val loss = (res.values[0] - res.valueOf(chosen)).coerceAtLeast(0f)
        val best = IntArray(cards.size) { Actions.dest(res.best, it) }
        return Feedback(loss, false, describe(cards, best))
    }

    private fun describe(cards: IntArray, dests: IntArray): String {
        val names = arrayOf("top", "middle", "bottom")
        val parts = ArrayList<String>()
        for (r in 0..2) {
            val cs = cards.indices.filter { dests[it] == r }.map { cardLabel(cards[it]) }
            if (cs.isNotEmpty()) parts.add("${cs.joinToString(" ")} ${names[r]}")
        }
        val d = cards.indices.filter { dests[it] == Actions.DISCARD }.map { cardLabel(cards[it]) }
        if (d.isNotEmpty()) parts.add("discard ${d.joinToString(" ")}")
        return parts.joinToString(", ")
    }

    private fun publish(phase: Phase? = null, feedback: Feedback? = null, keepFeedback: Boolean = false) {
        val sd = game.showdown
        val humanTurn = !game.handOver && game.toAct == Game.HUMAN
        val ph = phase ?: when {
            sd != null -> Phase.SHOWDOWN
            humanTurn -> Phase.HUMAN
            else -> Phase.AI
        }
        var dealt = if (humanTurn && ph == Phase.HUMAN) game.dealt.toList() else emptyList()
        if (dealt.size == Rules.FANTASY_CARDS) {
            dealt = dealt.sortedWith(compareByDescending<Int> { Cards.rank(it) }.thenBy { Cards.suit(it) })
        }
        val aiNew = HashSet<Int>()
        val aiCards = game.lastAiCards
        for (i in aiCards.indices) if (Actions.dest(game.lastAiAction, i) != Actions.DISCARD) aiNew.add(aiCards[i])
        val hl = handLoss
        val sl = sessionLoss
        _state.update { s ->
            s.copy(
                phase = ph,
                handNumber = game.handNumber,
                total = game.total,
                street = game.street,
                humanFirst = game.first == Game.HUMAN,
                humanRows = rows(game.sim.boards[Game.HUMAN]),
                aiRows = rows(game.sim.boards[Game.AI]),
                aiHidden = game.fantasy[Game.AI] && sd == null,
                humanFantasy = game.fantasy[Game.HUMAN],
                aiFantasy = game.fantasy[Game.AI],
                dealt = dealt,
                dests = List(dealt.size) { -1 },
                selected = if (dealt.isEmpty()) -1 else 0,
                aiNew = if (sd != null) emptySet() else aiNew,
                showdown = sd,
                feedback = feedback ?: if (keepFeedback) s.feedback else null,
                handLoss = hl,
                sessionLoss = sl,
                hintBusy = false,
            )
        }
    }

    private fun rows(b: Board): List<List<Int>> = (0..2).map { b.row(it).toList() }

    private fun saveMatch() {
        val fl = game.nextHandFantasy
        prefs.edit()
            .putInt("hand", game.handNumber)
            .putInt("total", game.total)
            .putBoolean("flHuman", fl[Game.HUMAN])
            .putBoolean("flAi", fl[Game.AI])
            .apply()
    }

    private fun loadSettings() = Settings(
        thinkMs = prefs.getInt("thinkMs", 2000),
        coach = prefs.getBoolean("coach", true),
        fourColor = prefs.getBoolean("fourColor", true),
    )
}

private fun <T> List<T>.set(i: Int, v: T): List<T> = toMutableList().also { it[i] = v }

private const val RANK_CHARS = "23456789TJQKA"
private const val SUIT_CHARS = "♣♦♥♠"

fun rankLabel(card: Int): String = RANK_CHARS[Cards.rank(card)].let { if (it == 'T') "10" else it.toString() }
fun suitLabel(card: Int): String = SUIT_CHARS[Cards.suit(card)].toString()
fun cardLabel(card: Int): String = rankLabel(card) + suitLabel(card)
