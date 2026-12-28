package moe.shizuku.manager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import moe.shizuku.manager.adb.AdbPairingService
import moe.shizuku.manager.home.showAccessibilityDialog
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.ui.ShizukuApp
import moe.shizuku.manager.ui.screen.SetupScreen
import moe.shizuku.manager.ui.theme.ShizukuTheme
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.notificationManager

class MainActivity : ComponentActivity() {

    /**
     * Starting Shizuku is announced in a notification, which also carries the buttons to retry or cancel the attempt
     * but on Android 13+ the app has to ask for the notification permission at runtime, or none of it is ever shown.
     */
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val openToolRoute = mutableStateOf<String?>(null)
    private val skipSetupForTool = mutableStateOf(false)

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return

        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)

        // A fresh install meets the guided setup instead of the notification dialog, because
        // that dialog is where the setup explains it: asked from here it arrived before anything
        // had been drawn, with nothing to say why. Installs that already knew the app, and a TV
        // with no keyboard-free way through a wizard, keep the dialog and go straight in.
        val showSetup =
            !ShizukuSettings.isSetupDone(this) && !EnvironmentUtils.isTelevision() && openToolRoute.value == null
        if (!showSetup) {
            requestNotificationPermission()
        }

        setContent {
            var setup by rememberSaveable { mutableStateOf(showSetup) }
            var startOnExtensions by rememberSaveable { mutableStateOf(false) }
            if (setup && !skipSetupForTool.value) {
                ShizukuTheme {
                    SetupScreen(
                        onFinish = {
                            // Skipping writes the same thing as finishing: the setup is not
                            // asked again, and whatever was left undone is still on the home
                            // screen, where it was before.
                            ShizukuSettings.setSetupDone()
                            startOnExtensions = false
                            setup = false
                        },
                        onOpenExtensions = {
                            ShizukuSettings.setSetupDone()
                            startOnExtensions = true
                            setup = false
                        },
                    )
                }
            } else {
                ShizukuApp(
                    onRunSetup = { setup = true },
                    openToolRoute = openToolRoute.value,
                    onOpenToolRouteConsumed = { openToolRoute.value = null },
                    initialTabExtensions = startOnExtensions,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /**
     * Handles the extras that start Shizuku or ask for the pairing dialog, including the request sent by the
     * accessibility service when it connects.
     */
    private fun handleIntent(intent: Intent?) {
        if (intent == null) return

        if (intent.getBooleanExtra(AppConstants.EXTRA_START_SERVICE_VIA_WADB, false)) {
            // Drawn anew, the activity gets the same intent again.
            intent.removeExtra(AppConstants.EXTRA_START_SERVICE_VIA_WADB)
            notificationManager.cancel(AdbPairingService.NOTIFICATION_ID)
            ShizukuReceiverStarter.start(
                this,
                forceStart = true,
                userInitiated = true,
                trigger = WADB_INTENT,
            )
        }

        if (intent.getBooleanExtra(AppConstants.EXTRA_SHOW_PAIRING_DIALOG, false)) {
            // Asked for by the pairing accessibility service as it connects. A throw here would
            // take the whole process down with it, service included, and Android then switches
            // the service back off - which is how it looked on TV. The home screen guards the
            // same call the same way.
            runCatching { showAccessibilityDialog() }
                .onFailure { Log.event(AppEvent(PAIRING_DIALOG_FAILED, ErrorClass.of(it))) }
        }

        openToolRoute(intent.getStringExtra(AppConstants.EXTRA_OPEN_TOOL))?.let { route ->
            intent.removeExtra(AppConstants.EXTRA_OPEN_TOOL)
            openToolRoute.value = route
            skipSetupForTool.value = true
        }
    }
}
