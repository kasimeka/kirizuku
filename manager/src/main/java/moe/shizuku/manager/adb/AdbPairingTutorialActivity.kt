package moe.shizuku.manager.adb

import android.app.AppOpsManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.home.showAdbPairDialog
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PairingEvent
import moe.shizuku.manager.start.localHotspotPermission
import moe.shizuku.manager.start.localNetworkPermission
import moe.shizuku.manager.start.needsLocalHotspotPermissionFor
import moe.shizuku.manager.ui.theme.ShizukuTheme
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.notificationManager
import rikka.compatibility.DeviceCompatibility

class AdbPairingTutorialActivity : AppActivity() {

    companion object {
        private const val EXTRA_PAIR_IN_APP = "moe.shizuku.manager.extra.PAIR_IN_APP"

        /** The manual choice with legacy pairing on: the code is typed in a dialog here. */
        fun inAppPairingIntent(context: Context): Intent =
            Intent(context, AdbPairingTutorialActivity::class.java).putExtra(EXTRA_PAIR_IN_APP, true)
    }

    private var notificationEnabled by mutableStateOf(false)
    private var pairInApp = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        pairInApp = intent.getBooleanExtra(EXTRA_PAIR_IN_APP, false)
        // In-app pairing skips the tutorial: it describes the notification flow, which this mode exists to avoid.
        if (!pairInApp) notificationEnabled = isNotificationEnabled()
        val miui = DeviceCompatibility.isMiui()

        setContent {
            ShizukuTheme {
                AdbPairingTutorialScreen(
                    page =
                        if (pairInApp) {
                            TutorialPage.BehindDialog
                        } else {
                            TutorialPage.Steps(notificationEnabled, miui)
                        },
                    onBack = ::finish,
                    onDeveloperOptions = { SettingsHelper.launchOrHighlightWirelessDebugging(this) },
                    onNotificationSettings = { SettingsPage.Notifications.NotificationSettings.launch(this) },
                )
            }
        }

        if (pairInApp) {
            // The permissions are still needed for discovery, so ask for them first and then go straight to the
            // code dialog.
            startInAppPairing()
        } else if (notificationEnabled) {
            startPairingService()
        }
    }

    private fun isNotificationEnabled(): Boolean {
        val context = this

        val nm = context.notificationManager
        val channel = nm.getNotificationChannel(AdbPairingService.NOTIFICATION_CHANNEL)
        return nm.areNotificationsEnabled() &&
            (channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE)
    }

    override fun onResume() {
        super.onResume()
        if (pairInApp) return

        val newNotificationEnabled = isNotificationEnabled()
        if (newNotificationEnabled != notificationEnabled) {
            notificationEnabled = newNotificationEnabled

            if (newNotificationEnabled) {
                startPairingService()
            }
        }
    }

    private val startPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            // Start pairing whether or not the grants succeeded; a denial simply means
            // discovery/connect will fail and the service surfaces the error.
            if (pairInApp) showPairDialog() else doStartPairingService()
        }

    private fun startPairingService() {
        val missing = missingPairingPermissions()
        if (missing.isEmpty()) {
            doStartPairingService()
        } else {
            startPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    /**
     * Shared with the permissions page, which can grant them before pairing is reached. Pairing always discovers over
     * the local network; the hotspot is needed only for a following no-network (or forced-wireless) start, and asking
     * here means that start does not have to wait for an activity later.
     */
    private fun missingPairingPermissions(): List<String> {
        val method = ShizukuSettings.getStartMethod()
        return listOfNotNull(
                localNetworkPermission()?.takeIf {
                    checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
                },
                localHotspotPermission()?.takeIf { needsLocalHotspotPermissionFor(method) },
            )
            .distinct()
    }

    private fun startInAppPairing() {
        val missing = missingPairingPermissions()
        if (missing.isEmpty()) {
            showPairDialog()
        } else {
            startPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun showPairDialog() {
        if (isFinishing) return
        showAdbPairDialog(this) { finish() }
    }

    private fun doStartPairingService() {
        val intent = AdbPairingService.startIntent(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                startOrFallBack(intent)
            } else {
                startForegroundService(intent)
            }
        } catch (e: IllegalStateException) {
            Log.event(PairingEvent(SERVICE_START_FAILED, ErrorClass.of(e)))
        } catch (e: SecurityException) {
            Log.event(PairingEvent(SERVICE_START_FAILED, ErrorClass.of(e)))
        }
    }

    /** Starts the service in the foreground, or as a plain service where the platform does not allow that. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun startOrFallBack(intent: Intent) {
        try {
            startForegroundService(intent)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.event(PairingEvent(FOREGROUND_REFUSED, ErrorClass.of(e)))
            val mode =
                getSystemService(AppOpsManager::class.java)
                    .noteOpNoThrow("android:start_foreground", android.os.Process.myUid(), packageName, null, null)
            if (mode == AppOpsManager.MODE_ERRORED) {
                Toast.makeText(this, "OP_START_FOREGROUND is denied. What are you doing?", Toast.LENGTH_LONG).show()
            }
            startService(intent)
        }
    }
}
