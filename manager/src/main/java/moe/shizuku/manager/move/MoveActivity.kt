package moe.shizuku.manager.move

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import moe.shizuku.manager.settings.RestoreActivity
import moe.shizuku.manager.ui.theme.ShizukuTheme

/** Explains the move, and stays in front while it happens. Closing it leaves the move where it is. */
class MoveActivity : ComponentActivity() {
    /** The answer still comes to this activity when it was made again meanwhile, so it is not asked for twice. */
    private var isAwaitingAnswer = false

    private val handover =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            isAwaitingAnswer = false
            Mover.answered(RestoreActivity.answerIn(result.data))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isAwaitingAnswer = savedInstanceState?.getBoolean(KEY_AWAITING) == true
        if (Mover.move.value == null) {
            finish()
            return
        }
        enableEdgeToEdge()
        setContent {
            val move by Mover.move.collectAsState()
            ShizukuTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    move?.let { now ->
                        LaunchedEffect(now.stage) { goOn(now.stage) }
                        MoveScreen(
                            move = now,
                            onEvent = Mover::send,
                            onRemove = { Mover.remove(this) },
                            onClose = ::finish,
                        )
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_AWAITING, isAwaitingAnswer)
    }

    private fun goOn(stage: MoveStage) {
        when (stage) {
            MoveStage.Doing(HANDING_OVER) ->
                if (!isAwaitingAnswer) {
                    Mover.handover()?.let {
                        isAwaitingAnswer = true
                        handover.launch(it)
                    }
                }
            MoveStage.Doing(CONFIRMED) -> Mover.finishIn(this)
            else -> Mover.work()
        }
    }

    companion object {
        private const val KEY_AWAITING = "awaiting"

        fun open(context: Context) = context.startActivity(Intent(context, MoveActivity::class.java))

        fun offer(context: Context, app: NewApp) {
            Mover.offer(app)
            open(context)
        }
    }
}
