package moe.shizuku.manager.stop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.utils.beyondScreens

internal sealed interface StopProgress {
    data object Asking : StopProgress

    data object UnderWay : StopProgress

    data class Through(val outcome: StopOutcome) : StopProgress
}

/** One question and the stop that it leads to, which goes on and is answered though the screen is drawn anew. */
internal class StopRun(
    private val scope: CoroutineScope = beyondScreens,
    private val stop: (StopMark) -> StopOutcome = { stopShizuku(ShizukuApplication.appContext, it, byUser = true) },
) : ViewModel() {
    /** What a screen with more on it than the question asks. */
    var question by mutableStateOf<StopMark?>(null)
        private set

    var progress by mutableStateOf<StopProgress>(StopProgress.Asking)
        private set

    fun ask(mark: StopMark) {
        if (question == null) question = mark
    }

    fun begin(mark: StopMark) {
        if (progress != StopProgress.Asking) return
        progress = StopProgress.UnderWay
        val _ = scope.launch {
            var next: StopProgress = StopProgress.Asking
            try {
                next = StopProgress.Through(withContext(Dispatchers.IO) { stop(mark) })
            } finally {
                // A stop that failed can be asked for again.
                progress = next
            }
        }
    }

    /** The screen has the answer. */
    fun close() {
        question = null
        progress = StopProgress.Asking
    }
}
