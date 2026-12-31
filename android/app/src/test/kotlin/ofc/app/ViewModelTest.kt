package ofc.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Drives the real view model (real network, real search) through whole hands. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewModelTest {
    private fun await(vm: GameViewModel, what: String, cond: (UiState) -> Boolean): UiState {
        val end = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < end) {
            val s = vm.state.value
            if (cond(s)) return s
            Thread.sleep(10)
        }
        throw AssertionError("timed out waiting for $what; state = ${vm.state.value}")
    }

    @Test
    fun playsHandsEndToEnd() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = GameViewModel(app)
        vm.updateSettings(Settings(thinkMs = 500, coach = true))
        var sawFeedback = false
        repeat(3) { hand ->
            var moves = 0
            while (true) {
                val s = await(vm, "a turn or showdown") { it.phase == Phase.HUMAN || it.phase == Phase.SHOWDOWN }
                if (s.phase == Phase.SHOWDOWN) break
                assertTrue(s.dealt.size == 5 || s.dealt.size == 3 || s.dealt.size == 14)
                if (moves == 1) {
                    // take the engine's suggestion once per hand
                    vm.hint()
                    await(vm, "hint") { !it.hintBusy && it.canConfirm }
                } else {
                    // fill rows bottom-up with whatever is selected
                    var guard = 0
                    while (!vm.state.value.canConfirm) {
                        assertTrue("could not place cards", guard++ < 100)
                        val cur = vm.state.value
                        val row = (2 downTo 0).first { r ->
                            cur.humanRows[r].size + cur.dests.count { it == r } < intArrayOf(3, 5, 5)[r]
                        }
                        vm.tapRow(row)
                    }
                }
                vm.confirm()
                moves++
                val after = await(vm, "move to be processed") { it.phase != Phase.REVIEW && (it.phase != Phase.HUMAN || it.dealt != s.dealt) }
                if (after.feedback != null) sawFeedback = true
            }
            val sd = vm.state.value
            assertNotNull(sd.showdown)
            assertEquals(13, sd.humanRows.sumOf { it.size })
            assertEquals(13, sd.aiRows.sumOf { it.size })
            assertEquals(hand + 1, sd.handNumber)
            vm.nextHand()
            await(vm, "next hand") { it.handNumber == hand + 2 }
        }
        assertTrue("coach feedback should appear", sawFeedback)
    }

    @Test
    fun trainingModePreparesAndGradesPuzzles() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = GameViewModel(app)
        await(vm, "match ready") { it.phase == Phase.HUMAN || it.phase == Phase.SHOWDOWN }
        val before = vm.state.value
        vm.openTraining()
        assertEquals(TrainStage.SETUP, vm.state.value.training?.stage)
        vm.startTraining(5)
        val end = System.currentTimeMillis() + 600_000
        while (vm.state.value.training?.stage != TrainStage.PUZZLE) {
            assertTrue("puzzles not ready in time", System.currentTimeMillis() < end)
            Thread.sleep(50)
        }
        repeat(5) { i ->
            val s = vm.state.value
            assertEquals(i, s.training!!.index)
            assertTrue(s.dealt.size == 5 || s.dealt.size == 3)
            assertEquals(s.dealt.size, s.dealt.toSet().size)
            val onBoard = (s.humanRows + s.aiRows).flatten()
            assertTrue("dealt cards must not already be on the board", s.dealt.none { it in onBoard })
            var guard = 0
            while (!vm.state.value.canConfirm) {
                assertTrue(guard++ < 100)
                val cur = vm.state.value
                val row = (2 downTo 0).first { r ->
                    cur.humanRows[r].size + cur.dests.count { it == r } < intArrayOf(3, 5, 5)[r]
                }
                vm.tapRow(row)
            }
            vm.confirm()
            val a = vm.state.value.training!!
            assertEquals(TrainStage.ANSWER, a.stage)
            assertTrue(a.lines.isNotEmpty() && a.lines[0].accepted)
            assertTrue(a.lines.any { it.yours })
            assertEquals(a.correct, a.loss == 0f)
            val explained = await(vm, "explanation") { it.training!!.plan.isNotEmpty() }.training!!
            assertEquals(4, explained.plan.size)
            assertTrue(explained.reasons.isNotEmpty())
            assertEquals(4, explained.table.size)
            vm.nextPuzzle()
        }
        assertEquals(TrainStage.SUMMARY, vm.state.value.training?.stage)
        vm.closeTraining()
        val back = await(vm, "back in the match") { it.training == null }
        assertEquals(before.humanRows, back.humanRows)
        assertEquals(before.dealt, back.dealt)
        assertEquals(before.handNumber, back.handNumber)
    }
}
