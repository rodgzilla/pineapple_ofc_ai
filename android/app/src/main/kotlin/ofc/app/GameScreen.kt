package ofc.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ofc.engine.Board
import ofc.engine.Eval
import ofc.engine.Rules
import ofc.engine.Showdown
import kotlin.math.abs

private val ROW_NAMES = arrayOf("Top", "Middle", "Bottom")

@Composable
fun GameScreen(
    state: UiState,
    onTapDealt: (Int) -> Unit,
    onTapRow: (Int) -> Unit,
    onConfirm: () -> Unit,
    onReset: () -> Unit,
    onHint: () -> Unit,
    onSort: (Boolean) -> Unit,
    onNextHand: () -> Unit,
    onNewMatch: () -> Unit,
    onSettings: (Settings) -> Unit,
    training: TrainingActions = TrainingActions(),
) {
    var showSettings by remember { mutableStateOf(false) }
    val tr = state.training
    // Preparing a puzzle set takes minutes: keep the screen (and so the CPU) awake meanwhile.
    val view = LocalView.current
    val keepAwake = tr?.stage == TrainStage.LOADING
    DisposableEffect(keepAwake) {
        view.keepScreenOn = keepAwake
        onDispose { view.keepScreenOn = false }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Palette.Felt).safeDrawingPadding().padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        if (state.phase == Phase.LOADING) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = Palette.Gold)
            return@BoxWithConstraints
        }
        // Card size: as large as the width allows, shrunk if the screen is short.
        val gap = 4.dp
        val labelW = 56.dp
        val byWidth = (maxWidth - labelW - gap * 4) / 5
        val byHeight = (maxHeight - 214.dp) / 6.9f / 1.38f
        val cardW = minOf(byWidth, byHeight, 76.dp)
        val aiW = cardW * 0.72f
        val fourColor = state.settings.fourColor

        if (tr != null && tr.stage != TrainStage.PUZZLE && tr.stage != TrainStage.ANSWER) {
            TrainingPanel(tr, training)
            return@BoxWithConstraints
        }
        Column(Modifier.fillMaxSize()) {
            if (tr != null) TrainingHeader(tr, training.close)
            else Header(state, onOpenSettings = { showSettings = true }, onTraining = training.open)
            Spacer(Modifier.height(4.dp))

            PlayerLabel(if (tr != null) "Opponent" else "AI", state.aiFantasy, if (!state.humanFirst) "acts first" else "")
            BoardView(
                rows = state.aiRows, cardW = aiW, gap = gap, labelW = labelW, fourColor = fourColor,
                hidden = state.aiHidden, highlight = state.aiNew,
                showdown = state.showdown, player = 1,
            )

            val answering = tr != null && tr.stage == TrainStage.ANSWER
            if (answering) Spacer(Modifier.height(8.dp)) else Spacer(Modifier.weight(1f))
            PlayerLabel("You", state.humanFantasy, if (state.humanFirst) "act first" else "")
            val tentative = state.dealt.indices.filter { state.dests[it] >= 0 }
            BoardView(
                rows = state.humanRows, cardW = cardW, gap = gap, labelW = labelW, fourColor = fourColor,
                tentative = (0..2).map { r -> tentative.filter { state.dests[it] == r } },
                dealt = state.dealt,
                onTapRow = if (state.phase == Phase.HUMAN) onTapRow else null,
                onTapTentative = onTapDealt,
                showdown = state.showdown, player = 0,
            )
            if (answering) Spacer(Modifier.height(8.dp)) else Spacer(Modifier.weight(1f))

            if (tr != null && tr.stage == TrainStage.ANSWER) {
                AnswerPanel(tr, training.next, Modifier.weight(1f))
            } else if (state.showdown != null) {
                ShowdownPanel(state, onNextHand)
            } else {
                StatusLine(state)
                Tray(state, cardW, gap, fourColor, onTapDealt)
                Spacer(Modifier.height(6.dp))
                Controls(state, onConfirm, onReset, onHint, onSort)
            }
        }
    }
    if (showSettings) {
        SettingsDialog(state.settings, onSettings, onNewMatch) { showSettings = false }
    }
}

@Composable
private fun Header(state: UiState, onOpenSettings: () -> Unit, onTraining: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Hand ${state.handNumber}", color = Palette.Muted, fontSize = 13.sp)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    signed(state.total),
                    color = if (state.total >= 0) Palette.Win else Palette.Lose,
                    fontSize = 24.sp, fontWeight = FontWeight.Bold,
                )
                Text("  points", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 3.dp))
            }
        }
        if (state.settings.coach && state.sessionLoss > 0f) {
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(end = 4.dp)) {
                Text("Given up vs engine", color = Palette.Muted, fontSize = 11.sp)
                Text("%.1f pts".format(state.sessionLoss), color = Palette.Cream, fontSize = 14.sp)
            }
        }
        TextButton(
            onClick = onTraining,
            enabled = state.phase == Phase.HUMAN || state.phase == Phase.SHOWDOWN,
        ) { Text("Training") }
        TextButton(onClick = onOpenSettings) { Text("Settings") }
    }
}

class TrainingActions(
    val open: () -> Unit = {},
    val start: (Int) -> Unit = {},
    val next: () -> Unit = {},
    val close: () -> Unit = {},
)

@Composable
private fun TrainingHeader(t: TrainingUi, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Training · street ${t.street}", color = Palette.Muted, fontSize = 13.sp)
            Text(
                "Puzzle ${t.index + 1} of ${t.total}", color = Palette.Cream,
                fontSize = 22.sp, fontWeight = FontWeight.Bold,
            )
        }
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(end = 4.dp)) {
            Text("Solved", color = Palette.Muted, fontSize = 11.sp)
            Text("${t.solved}", color = Palette.Cream, fontSize = 14.sp)
        }
        TextButton(onClick = onClose) { Text("Exit") }
    }
}

/** Setup, preparation progress and final summary of a training set. */
@Composable
private fun TrainingPanel(t: TrainingUi, actions: TrainingActions) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        when (t.stage) {
            TrainStage.SETUP -> {
                Text("Find the best move", color = Palette.Cream, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Each puzzle is a position from a hand in which both sides have played the " +
                        "engine's best move so far. Place your cards the way the engine would.",
                    color = Palette.Muted, fontSize = 14.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Every puzzle is analysed in depth before the set starts, and positions without " +
                        "a clear answer are thrown away, so preparing a set takes a few minutes.",
                    color = Palette.Muted, fontSize = 14.sp,
                )
                Spacer(Modifier.height(20.dp))
                Text("How many puzzles?", color = Palette.Cream, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (n in listOf(5, 10, 20)) Button(onClick = { actions.start(n) }) { Text("$n") }
                }
                Spacer(Modifier.height(20.dp))
                OutlinedButton(onClick = actions.close) { Text("Back to the match") }
            }
            TrainStage.LOADING -> {
                Text("Preparing puzzles", color = Palette.Cream, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("${t.ready} of ${t.total} ready", color = Palette.Muted, fontSize = 16.sp)
                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(
                    progress = { t.ready.toFloat() / t.total },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = Palette.Gold, trackColor = Palette.FeltDark,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    "Keep the app open. Each position is played out thousands of times.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                Spacer(Modifier.height(20.dp))
                OutlinedButton(onClick = actions.close) { Text("Cancel") }
            }
            TrainStage.SUMMARY -> {
                Text("Set complete", color = Palette.Cream, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Text(
                    "${t.solved} of ${t.total} solved",
                    color = if (t.solved * 2 >= t.total) Palette.Win else Palette.Lose,
                    fontSize = 22.sp, fontWeight = FontWeight.Bold,
                )
                Text(
                    "Given up in total: %.1f pts (%.2f per puzzle)".format(t.lossSum, t.lossSum / t.total),
                    color = Palette.Muted, fontSize = 14.sp,
                )
                Spacer(Modifier.height(20.dp))
                Text("Another set?", color = Palette.Cream, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (n in listOf(5, 10, 20)) Button(onClick = { actions.start(n) }) { Text("$n") }
                }
                Spacer(Modifier.height(20.dp))
                OutlinedButton(onClick = actions.close) { Text("Back to the match") }
            }
            else -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally), color = Palette.Gold)
        }
    }
}

@Composable
private fun AnswerPanel(t: TrainingUi, onNext: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(Palette.FeltDark, RoundedCornerShape(12.dp)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (t.correct) "Correct" else "Not the best move",
                    color = if (t.correct) Palette.Win else Palette.Lose,
                    fontSize = 22.sp, fontWeight = FontWeight.Bold,
                )
                if (!t.correct) Text("Gave up %.1f pts".format(t.loss), color = Palette.Muted, fontSize = 13.sp)
            }
            Button(onClick = onNext) { Text(if (t.index + 1 >= t.total) "Finish" else "Next") }
        }
        Spacer(Modifier.height(6.dp))
        // The explanation can be longer than the space left under the boards: it scrolls.
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            for (l in t.lines) {
                Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        (if (l.accepted) "✓ " else "   ") + l.text + if (l.yours) "  (you)" else "",
                        color = if (l.accepted) Palette.Win else if (l.yours) Palette.Lose else Palette.Muted,
                        fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "%+.1f".format(l.value), color = Palette.Cream, fontSize = 13.sp,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            if (t.plan.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("Working out the explanation…", color = Palette.Muted, fontSize = 13.sp)
            } else if (t.table.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(t.plan[0], color = Palette.Muted, fontSize = 13.sp)
            } else {
                SectionTitle(if (t.correct) "Why it beats the runner-up" else "Why it beats your move")
                for (r in t.reasons) Bullet(r)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text("", Modifier.weight(1.4f))
                    Text("Best", Modifier.weight(1f), color = Palette.Win, fontSize = 12.sp, textAlign = TextAlign.End)
                    Text(t.comparedWith, Modifier.weight(1f), color = Palette.Muted, fontSize = 12.sp, textAlign = TextAlign.End)
                }
                for ((label, best, other) in t.table) {
                    Row(Modifier.fillMaxWidth()) {
                        Text(label, Modifier.weight(1.4f), color = Palette.Muted, fontSize = 13.sp)
                        Text(best, Modifier.weight(1f), color = Palette.Cream, fontSize = 13.sp, textAlign = TextAlign.End)
                        Text(other, Modifier.weight(1f), color = Palette.Cream, fontSize = 13.sp, textAlign = TextAlign.End)
                    }
                }
                SectionTitle("What the best move is building")
                for (p in t.plan) Bullet(p)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (t.exact) "The move values are exact: every possible final draw was counted. The percentages come from playouts."
                    else "Percentages are how the hand ended across thousands of playouts of this position.",
                    color = Palette.Muted, fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, color = Palette.Gold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
    )
}

@Composable
private fun Bullet(text: String) {
    Row(Modifier.padding(vertical = 1.dp)) {
        Text("•  ", color = Palette.Muted, fontSize = 13.sp)
        Text(text, color = Palette.Cream, fontSize = 13.sp, lineHeight = 17.sp)
    }
}

@Composable
private fun PlayerLabel(name: String, fantasy: Boolean, note: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 3.dp)) {
        Text(name, color = Palette.Cream, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        if (fantasy) {
            Spacer(Modifier.width(8.dp))
            Text(
                "FANTASYLAND", color = Color(0xFF2A1F00), fontSize = 10.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.background(Palette.Gold, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
        if (note.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(note, color = Palette.Muted, fontSize = 12.sp)
        }
    }
}

/**
 * One player's three rows. Committed cards first, then (for the human) cards
 * placed this turn but not yet confirmed, then empty slots.
 */
@Composable
private fun BoardView(
    rows: List<List<Int>>,
    cardW: Dp,
    gap: Dp,
    labelW: Dp,
    fourColor: Boolean,
    hidden: Boolean = false,
    highlight: Set<Int> = emptySet(),
    tentative: List<List<Int>> = listOf(emptyList(), emptyList(), emptyList()),
    dealt: List<Int> = emptyList(),
    onTapRow: ((Int) -> Unit)? = null,
    onTapTentative: (Int) -> Unit = {},
    showdown: Showdown?,
    player: Int,
) {
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        for (r in 0..2) {
            val cap = Board.CAP[r]
            val rowMod = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .then(
                    if (onTapRow != null) Modifier.clickable(onClickLabel = "Place in ${ROW_NAMES[r]} row") { onTapRow(r) }
                    else Modifier
                )
            Row(rowMod, verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    // top row is centred over the five-card rows
                    if (cap == 3) Spacer(Modifier.width(cardW))
                    if (hidden) {
                        repeat(cap) { CardBack(cardW) }
                    } else {
                        for (c in rows[r]) CardView(c, cardW, fourColor, ring = if (c in highlight) Palette.Gold else null)
                        for (i in tentative[r]) {
                            CardView(
                                dealt[i], cardW, fourColor, ring = Palette.Gold, dimmed = false,
                                onClick = { onTapTentative(i) }, clickLabel = "Take back",
                            )
                        }
                        repeat(cap - rows[r].size - tentative[r].size) { EmptySlot(cardW) }
                    }
                    if (cap == 3) Spacer(Modifier.width(cardW))
                }
                Spacer(Modifier.width(6.dp))
                RowInfo(r, rows[r], showdown, player, Modifier.width(labelW))
            }
        }
    }
}

/** Right of each row: the row name while playing; result and royalties at showdown. */
@Composable
private fun RowInfo(row: Int, cards: List<Int>, showdown: Showdown?, player: Int, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.Start) {
        if (showdown == null) {
            Text(ROW_NAMES[row], color = Palette.Muted, fontSize = 11.sp, maxLines = 1)
            val roy = liveRoyalty(row, cards)
            if (roy > 0) Text("+$roy", color = Palette.Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        } else {
            val res = showdown.rows[player][row]
            if (showdown.foul[player]) {
                if (row == 1) Text("FOUL", color = Palette.Lose, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            } else {
                val (label, color) = when (res.outcome) {
                    1 -> "Win" to Palette.Win
                    -1 -> "Lose" to Palette.Lose
                    else -> "Tie" to Palette.Muted
                }
                Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                if (res.royalty > 0) Text("+${res.royalty}", color = Palette.Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun liveRoyalty(row: Int, cards: List<Int>): Int {
    if (cards.size != Board.CAP[row]) return 0
    return when (row) {
        0 -> Eval.royaltyTop(Eval.eval3(cards[0], cards[1], cards[2]))
        1 -> Eval.royaltyMiddle(Eval.eval5(cards[0], cards[1], cards[2], cards[3], cards[4]))
        else -> Eval.royaltyBottom(Eval.eval5(cards[0], cards[1], cards[2], cards[3], cards[4]))
    }
}

@Composable
private fun StatusLine(state: UiState) {
    val text = when (state.phase) {
        Phase.AI -> "AI is thinking…"
        Phase.REVIEW -> "Checking your move…"
        Phase.HUMAN -> when (state.dealt.size) {
            5 -> "Place all five cards"
            3 -> "Place two cards — the third is discarded"
            else -> "Fantasyland: set 13 cards, discard one"
        }
        else -> ""
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        state.feedback?.let { FeedbackLine(it) }
        Text(text, color = Palette.Muted, fontSize = 13.sp)
    }
}

@Composable
private fun FeedbackLine(fb: Feedback) {
    val ok = fb.agrees || fb.loss < 0.15f
    val head = when {
        fb.agrees -> "Engine agrees with your move"
        ok -> "Close call (−%.2f)".format(fb.loss)
        else -> "Gave up %.1f pts".format(fb.loss)
    }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 3.dp)
            .background(Palette.FeltDark, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            if (fb.agrees) head else "$head · engine: ${fb.better}",
            color = if (ok) Palette.Win else Palette.Lose, fontSize = 12.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The cards in hand. Placed cards leave a gap so the hand does not reshuffle under your finger. */
@Composable
private fun Tray(state: UiState, cardW: Dp, gap: Dp, fourColor: Boolean, onTapDealt: (Int) -> Unit) {
    val fantasy = state.dealt.size == Rules.FANTASY_CARDS
    val w = if (fantasy) cardW * 0.72f else cardW
    val perRow = if (fantasy) 7 else 5
    val lines = if (fantasy) 2 else 1
    Column(
        Modifier.fillMaxWidth().height((w * 1.38f + 10.dp) * lines),
        verticalArrangement = Arrangement.spacedBy(gap, Alignment.Bottom),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (chunk in state.dealt.indices.chunked(perRow)) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.Bottom) {
                for (i in chunk) {
                    if (state.dests[i] >= 0) {
                        Spacer(Modifier.size(w, w * 1.38f))
                    } else {
                        val sel = state.selected == i
                        CardView(
                            state.dealt[i], w, fourColor,
                            ring = if (sel) Palette.Gold else null,
                            modifier = Modifier.offset(y = if (sel) (-8).dp else 0.dp),
                            onClick = if (state.phase == Phase.HUMAN) ({ onTapDealt(i) }) else null,
                            clickLabel = "Select",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Controls(
    state: UiState, onConfirm: () -> Unit, onReset: () -> Unit, onHint: () -> Unit, onSort: (Boolean) -> Unit,
) {
    val human = state.phase == Phase.HUMAN
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (human && state.dealt.size == Rules.FANTASY_CARDS) {
            TextButton(onClick = { onSort(false) }) { Text("Rank") }
            TextButton(onClick = { onSort(true) }) { Text("Suit") }
        }
        TextButton(onClick = onReset, enabled = human && state.placedCount > 0) { Text("Reset") }
        if (state.training == null) {
            TextButton(onClick = onHint, enabled = human && !state.hintBusy) {
                Text(if (state.hintBusy) "Thinking…" else "Hint")
            }
        }
        Spacer(Modifier.weight(1f))
        if (state.phase == Phase.AI || state.phase == Phase.REVIEW) {
            CircularProgressIndicator(Modifier.size(22.dp), color = Palette.Gold, strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
        }
        Button(onClick = onConfirm, enabled = state.canConfirm) { Text("Confirm") }
    }
}

@Composable
private fun ShowdownPanel(state: UiState, onNextHand: () -> Unit) {
    val sd = state.showdown ?: return
    val lines = ArrayList<String>()
    when {
        sd.foul[0] && sd.foul[1] -> lines.add("Both hands fouled")
        sd.foul[0] -> lines.add("You fouled: −6 and the AI's royalties")
        sd.foul[1] -> lines.add("The AI fouled: +6 and your royalties")
        else -> {
            val rowPts = sd.rows[0].sumOf { it.outcome }
            val rows = if (sd.scooped == 0) "Scoop +6" else if (sd.scooped == 1) "Scooped −6" else "Rows ${signed(rowPts)}"
            lines.add("$rows · Royalties ${sd.royalties[0]} – ${sd.royalties[1]}")
        }
    }
    if (sd.fantasyNext[0]) lines.add(if (state.humanFantasy) "You stay in Fantasyland" else "You are in Fantasyland next hand")
    if (sd.fantasyNext[1]) lines.add(if (state.aiFantasy) "The AI stays in Fantasyland" else "The AI is in Fantasyland next hand")
    if (state.settings.coach && state.handLoss >= 0.05f) {
        lines.add("Given up vs engine this hand: %.1f pts".format(state.handLoss))
    }
    Column(
        Modifier.fillMaxWidth().background(Palette.FeltDark, RoundedCornerShape(12.dp)).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        sd.points > 0 -> "You win ${sd.points}"
                        sd.points < 0 -> "You lose ${abs(sd.points)}"
                        else -> "Push"
                    },
                    color = if (sd.points > 0) Palette.Win else if (sd.points < 0) Palette.Lose else Palette.Cream,
                    fontSize = 24.sp, fontWeight = FontWeight.Bold,
                )
                for (l in lines) Text(l, color = Palette.Muted, fontSize = 13.sp)
            }
            Button(onClick = onNextHand) { Text("Next hand") }
        }
    }
}

@Composable
private fun SettingsDialog(settings: Settings, onChange: (Settings) -> Unit, onNewMatch: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
        dismissButton = { TextButton(onClick = { onNewMatch(); onClose() }) { Text("Reset score") } },
        title = { Text("Settings") },
        text = {
            Column {
                Text("AI thinking time per move", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("Longer is stronger.", color = Palette.Muted, fontSize = 12.sp)
                for ((ms, label) in listOf(500 to "Fast · 0.5 s", 2000 to "Strong · 2 s", 5000 to "Stronger · 5 s", 12000 to "Maximum · 12 s")) {
                    Row(
                        Modifier.fillMaxWidth().height(40.dp).selectable(
                            selected = settings.thinkMs == ms, role = Role.RadioButton,
                            onClick = { onChange(settings.copy(thinkMs = ms)) },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = settings.thinkMs == ms, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(label)
                    }
                }
                Spacer(Modifier.height(8.dp))
                ToggleRow("Coach", "Rate each of my moves against the engine", settings.coach) {
                    onChange(settings.copy(coach = it))
                }
                ToggleRow("Four-colour deck", "Clubs green, diamonds blue", settings.fourColor) {
                    onChange(settings.copy(fourColor = it))
                }
            }
        },
    )
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(subtitle, color = Palette.Muted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ---- cards ----

private fun suitColor(card: Int, fourColor: Boolean): Color = when (card and 3) {
    0 -> if (fourColor) Palette.Club else Palette.Spade
    1 -> if (fourColor) Palette.Diamond else Palette.Heart
    2 -> Palette.Heart
    else -> Palette.Spade
}

@Composable
fun CardView(
    card: Int,
    width: Dp,
    fourColor: Boolean,
    modifier: Modifier = Modifier,
    ring: Color? = null,
    dimmed: Boolean = false,
    onClick: (() -> Unit)? = null,
    clickLabel: String? = null,
) {
    val shape = RoundedCornerShape(width * 0.12f)
    val color = suitColor(card, fourColor)
    val name = cardLabel(card)
    Box(
        modifier
            .size(width, width * 1.38f)
            .clip(shape)
            .background(if (dimmed) Palette.CardFace.copy(alpha = 0.6f) else Palette.CardFace)
            .then(if (ring != null) Modifier.border(2.5.dp, ring, shape) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, onClick = onClick) else Modifier)
            .semantics { contentDescription = name },
    ) {
        Column(
            Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                rankLabel(card), color = color, fontWeight = FontWeight.Bold,
                fontSize = (width.value * 0.46f).sp, lineHeight = (width.value * 0.5f).sp,
                textAlign = TextAlign.Center, maxLines = 1,
            )
            Text(
                suitLabel(card), color = color,
                fontSize = (width.value * 0.42f).sp, lineHeight = (width.value * 0.46f).sp,
                textAlign = TextAlign.Center, maxLines = 1,
            )
        }
    }
}

@Composable
private fun CardBack(width: Dp) {
    val shape = RoundedCornerShape(width * 0.12f)
    Box(
        Modifier.size(width, width * 1.38f).clip(shape).background(Palette.CardBack)
            .border(2.dp, Palette.CardFace.copy(alpha = 0.5f), shape)
    )
}

@Composable
private fun EmptySlot(width: Dp) {
    val shape = RoundedCornerShape(width * 0.12f)
    Box(Modifier.size(width, width * 1.38f).border(1.dp, Palette.Slot, shape))
}

private fun signed(v: Int) = if (v > 0) "+$v" else if (v < 0) "−${abs(v)}" else "0"
