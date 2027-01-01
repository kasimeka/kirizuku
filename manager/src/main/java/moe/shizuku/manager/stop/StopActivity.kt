package moe.shizuku.manager.stop

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.ui.theme.ShizukuTheme
import moe.shizuku.manager.widget.redrawWidgets

/** The question over whatever is on screen, for the tile and the widget. */
class StopActivity : ComponentActivity() {
    companion object {
        fun intent(context: Context): Intent =
            Intent(context, StopActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ShizukuTheme {
                StopQuestion(StopMark.STOP) { stopped ->
                    if (stopped) redrawWidgets(this, CoreSwitch.SERVICE, on = false)
                    finish()
                }
            }
        }
    }
}
