package ofc.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val vm: GameViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by vm.state.collectAsStateWithLifecycle()
            OfcTheme {
                GameScreen(
                    state = state,
                    onTapDealt = vm::tapDealt,
                    onTapRow = vm::tapRow,
                    onConfirm = vm::confirm,
                    onReset = vm::resetPlacement,
                    onHint = vm::hint,
                    onSort = vm::sortDealt,
                    onNextHand = vm::nextHand,
                    onNewMatch = vm::newMatch,
                    onSettings = vm::updateSettings,
                    training = TrainingActions(vm::openTraining, vm::startTraining, vm::nextPuzzle, vm::closeTraining),
                )
            }
        }
    }
}
