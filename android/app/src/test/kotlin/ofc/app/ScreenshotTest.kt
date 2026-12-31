package ofc.app

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.captureRoboImage
import ofc.engine.Cards
import ofc.engine.RowResult
import ofc.engine.Showdown
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the main screen in its key states to PNGs under build/shots (no device needed). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class ScreenshotTest {
    private fun cards(s: String) = if (s.isBlank()) emptyList() else Cards.parseAll(s).toList()
    private fun rows(t: String, m: String, b: String) = listOf(cards(t), cards(m), cards(b))

    @Composable
    private fun Screen(state: UiState) = OfcTheme {
        GameScreen(state, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }

    private fun shot(name: String, state: UiState) =
        captureRoboImage("build/shots/$name.png") { Screen(state) }

    private val mid = UiState(
        phase = Phase.HUMAN, handNumber = 12, total = 34, street = 3, humanFirst = true,
        humanRows = rows("Qs", "8h 8d 3c", "Ac Kc 9c"),
        aiRows = rows("Kd 4s", "Jh Jd 6s", "As Ad 7h 7c"),
        aiNew = cards("4s 7c").toSet(),
        dealt = cards("Qh 2c 5d"), dests = listOf(0, -1, -1), selected = 1,
        feedback = Feedback(0.8f, false, "Q♥ top, 2♣ bottom, discard 5♦"),
        sessionLoss = 3.4f,
    )

    @Test fun midHand() = shot("mid", mid)

    @Test fun firstStreet() = shot("first", UiState(
        phase = Phase.HUMAN, handNumber = 1, total = 0, street = 1,
        dealt = cards("As Kh Td 9d 2c"), dests = List(5) { -1 }, selected = 0,
    ))

    @Test fun aiThinking() = shot("thinking", mid.copy(
        phase = Phase.AI, dealt = emptyList(), dests = emptyList(), selected = -1,
        feedback = Feedback(0f, true, ""),
    ))

    @Test fun fantasy() = shot("fantasy", UiState(
        phase = Phase.HUMAN, handNumber = 7, total = -12, street = 0, humanFantasy = true,
        aiHidden = false,
        dealt = cards("As Ah Ks Kd Qc Jc Tc 9c 8c 7h 7d 4s 3h 2d"),
        dests = listOf(0, 0, -1, -1, 2, 2, 2, 2, 2, -1, -1, -1, -1, -1), selected = 2,
    ))

    @Test fun aiFantasy() = shot("aifantasy", mid.copy(aiHidden = true, aiFantasy = true, aiNew = emptySet(), feedback = null))

    @Test fun showdown() = shot("showdown", UiState(
        phase = Phase.SHOWDOWN, handNumber = 12, total = 41,
        humanRows = rows("Qs Qh 4d", "8h 8d 3c 3s Kh", "Ac Kc 9c 5c 2c"),
        aiRows = rows("Kd 4s 9h", "Jh Jd 6s 6d Th", "As Ad 7h 7c 7s"),
        showdown = Showdown(
            booleanArrayOf(false, false),
            arrayOf(
                arrayOf(RowResult(0, 7, 1), RowResult(0, 0, -1), RowResult(0, 4, -1)),
                arrayOf(RowResult(0, 0, -1), RowResult(0, 0, 1), RowResult(0, 6, 1)),
            ),
            intArrayOf(11, 6), -1, 4, booleanArrayOf(true, false),
        ),
        handLoss = 1.2f, sessionLoss = 4.6f,
    ))

    @Test fun trainingSetup() = shot("train_setup", mid.copy(training = TrainingUi()))

    @Test fun trainingLoading() = shot("train_loading", mid.copy(training = TrainingUi(TrainStage.LOADING, total = 10, ready = 4)))

    @Test fun trainingPuzzle() = shot("train_puzzle", mid.copy(
        feedback = null, aiNew = emptySet(),
        training = TrainingUi(TrainStage.PUZZLE, total = 10, index = 3, solved = 2, street = 3),
    ))

    @Test fun trainingAnswer() = shot("train_answer", mid.copy(
        phase = Phase.REVIEW, feedback = null, aiNew = emptySet(), dests = listOf(0, 2, -1), selected = -1,
        training = TrainingUi(
            TrainStage.ANSWER, total = 10, index = 3, solved = 2, street = 3, correct = false, loss = 1.2f,
            lines = listOf(
                MoveLine("Q♥ top, 5♦ middle, discard 2♣", 4.4f, true, false),
                MoveLine("Q♥ top, 2♣ bottom, discard 5♦", 3.2f, false, true),
                MoveLine("2♣ bottom, 5♦ middle, discard Q♥", 1.1f, false, false),
            ),
            comparedWith = "Yours",
            reasons = listOf(
                "Collects more royalties (4.1 vs 2.9 per hand, mostly on the bottom: a flush there 41% vs 22%): +1.2 pts.",
                "Fantasyland more often (38% vs 35% for yours): +0.3 pts.",
            ),
            table = listOf(
                Triple("Fantasyland", "38%", "35%"), Triple("Fouls", "21%", "20%"),
                Triple("Royalties", "4.1", "2.9"), Triple("Row points", "+0.6", "+0.5"),
            ),
            plan = listOf(
                "Top is settled: a pair — fantasyland if the hand holds up (38%).",
                "Middle is drawing to trips (9%); otherwise two pair 31% or a pair 55%.",
                "Bottom is drawing to a flush (41%); otherwise a pair 30% or high card 21%.",
                "It fouls 21% of the time and reaches fantasyland 38%.",
            ),
        ),
    ))

    @Test fun trainingSummary() = shot("train_summary", mid.copy(
        training = TrainingUi(TrainStage.SUMMARY, total = 10, solved = 7, lossSum = 3.4f),
    ))
}
