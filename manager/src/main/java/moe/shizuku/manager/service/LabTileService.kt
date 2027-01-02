package moe.shizuku.manager.service

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.lockdown.Lockdowns
import moe.shizuku.manager.lockdown.UnlockActivity
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.SwitchIcon
import moe.shizuku.manager.utils.pendingActivity

/**
 * One whole-feature switch as a tile in the shade.
 *
 * The subclasses at the bottom of this file are nothing but which switch they are: everything a tile does - reading the
 * state when the shade is drawn, flipping it off the main thread, and opening the app when the switch cannot be moved
 * at all - is here once.
 *
 * The state is asked of whatever owns it rather than remembered, so a change made in the app, by the widget, by another
 * app writing the same setting, or by the platform is what the tile says the next time it is looked at. Unavailable is
 * an answer of its own: a tile that guessed would be wrong in one direction or the other.
 */
abstract class LabTileService(private val switch: LabSwitch) : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()

        // Whoever holds a phone that is locked down may not change how it is set.
        if (Lockdowns.isOn()) {
            open(UnlockActivity.intent(this))
            return
        }

        // A locked phone that can still reach the shade must not be able to switch anything.
        // The check stays here rather than in LabSwitch because the app's own screens and the
        // home screen widgets are not quick tiles and are already behind the lock.
        if (ShizukuSettings.getSecureQuickTiles() && keyguardLocked()) {
            Toast.makeText(this, R.string.lab_switch_locked, Toast.LENGTH_SHORT).show()
            return
        }

        scope.launch {
            // A state that cannot be read is not a reason to do nothing: a redacted debug setting
            // still writes without the server, so the tap turns it on. Only a feature that could
            // not be moved at all - most often one that needs a server that is not there - lands
            // here with nothing.
            val current = readState()
            val question = if (current == true) switch.offQuestion(this@LabTileService) else null
            if (question != null) {
                withContext(Dispatchers.Main) { open(question) }
                return@launch
            }
            if (switch.toggle(this@LabTileService, current) == null) {
                // Opening the app is where that is fixed; the tile already says Unavailable, and
                // a tap that did nothing would be read as a broken tile.
                withContext(Dispatchers.Main) {
                    open(Intent(this@LabTileService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                return@launch
            }

            val state = readState()
            show(state)
            switch.announce(this@LabTileService, state)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refresh() {
        scope.launch { show(readState()) }
    }

    /** Whether the keyguard is up, which is when a secured tile may not change anything. */
    private fun keyguardLocked(): Boolean =
        (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true

    /**
     * The state, waited for a moment when it cannot be read yet.
     *
     * A process that has just been started - after an update, or after the system reclaimed it - has no binder in it
     * for the first moment, and the server hands one over as soon as it sees the process. Saying Unavailable during
     * that window would be true for a second and wrong for the rest of the day.
     */
    private fun readState(): Boolean? =
        (1..READ_ATTEMPTS).firstNotNullOfOrNull { attempt ->
            switch.isOn().also { if (it == null && attempt < READ_ATTEMPTS) Thread.sleep(READ_RETRY_MS) }
        }

    /** Draws the tile for [on], on the main thread, which is the only one allowed to. */
    private suspend fun show(on: Boolean?) {
        withContext(Dispatchers.Main) {
            val tile = qsTile ?: return@withContext
            val look = LabSwitch.Look.of(on)

            tile.state = look.tileState
            tile.label = getString(switch.label)
            // The very icon the Toolbox screen draws, rasterized at the size a tile wants.
            val size = (24 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
            tile.icon = Icon.createWithBitmap(SwitchIcon.bitmap(switch.image, size))
            tile.subtitle = getString(look.label)
            tile.updateTile()
        }
    }

    /** Opens a screen of the manager, collapsing the shade the way a tile click is allowed to. */
    @SuppressLint("StartActivityAndCollapseDeprecated") // The Intent form only runs where it is the only one.
    private fun open(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(pendingActivity(0, intent))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }

    private companion object {
        const val READ_ATTEMPTS = 3
        const val READ_RETRY_MS = 500L
    }
}

/** Never unavailable: Android passes no tap on then, and a tap does something in every state. The subtitle tells. */
internal val LabSwitch.Look.tileState: Int
    get() = if (this == ON) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE

// One class per tile because a Quick Settings tile *is* a component: the system binds the one the
// user put in the shade, and there is no way to hand it a parameter instead.

class ServiceTileService : LabTileService(CoreSwitch.SERVICE)

class HidingTileService : LabTileService(CoreSwitch.HIDING)

class DeveloperOptionsTileService : LabTileService(CoreSwitch.DEVELOPER_OPTIONS)

class UsbDebuggingTileService : LabTileService(CoreSwitch.USB_DEBUGGING)

class WirelessDebuggingTileService : LabTileService(CoreSwitch.WIRELESS_DEBUGGING)

class WatchdogTileService : LabTileService(CoreSwitch.WATCHDOG)
