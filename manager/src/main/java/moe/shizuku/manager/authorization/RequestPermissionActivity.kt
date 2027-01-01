package moe.shizuku.manager.authorization

import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.text.method.LinkMovementMethod
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.databinding.ConfirmationDialogBinding
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.labelOrPackage
import moe.shizuku.manager.utils.promptLabelHtml
import rikka.core.res.resolveColor
import rikka.html.text.HtmlCompat
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuManager
import rikka.shizuku.ShizukuPermission
import rikka.shizuku.protocol.PermissionDecision
import rikka.shizuku.server.PowerLevel

class RequestPermissionActivity : AppActivity() {

    private companion object {
        const val BINDER_WAIT_MS = 5000L
    }

    private lateinit var dialog: Dialog

    /** When the prompt came to the front last. */
    private var shownAtMs = 0L

    private var tooEarly: Toast? = null

    /**
     * The server that asks. An answer that another one gets, which may run as root, would be for a question unasked.
     */
    private var askedBy: IBinder? = null

    // A binder call rethrows whatever the server threw; the request is then left to time out on the client.
    @Suppress("TooGenericExceptionCaught")
    private fun setResult(request: PermissionRequest, allowed: Boolean, onetime: Boolean): Boolean {
        val decision =
            PermissionDecision(
                if (allowed) Allowed else Denied,
                if (onetime) OneTime else Permanent,
            )
        if (Shizuku.binder != askedBy) return false
        return try {
            ShizukuManager.dispatchPermissionConfirmationResult(
                request.uid,
                request.prompt.pid,
                request.prompt.requestCode,
                decision,
            )
            true
        } catch (e: Exception) {
            Log.event(ClientEvent(PERMISSION_RESULT_FAILED, error = ErrorClass.of(e)))
            false
        }
    }

    private fun checkSelfPermission(): Boolean {
        // A server that runs as root can grant runtime permissions itself, whatever this check answers.
        val notAdbShell =
            runCatching { Shizuku.requireServer().uid }.getOrDefault(Process.SHELL_UID) != Process.SHELL_UID
        val permission = ShizukuPermission.checkRemote("android.permission.GRANT_RUNTIME_PERMISSIONS") == Allowed
        if (permission || notAdbShell) return true

        val icon = getDrawable(R.drawable.ic_system_icon)
        icon?.setTint(theme.resolveColor(android.R.attr.colorAccent))

        val dialog =
            AlertDialog.Builder(this)
                .setIcon(icon)
                .setTitle("Shizuku: ${getString(R.string.app_management_dialog_adb_is_limited_title)}")
                .setMessage(
                    getString(R.string.app_management_dialog_adb_is_limited_message, Helps.ADB.get())
                        .toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE)
                )
                .setPositiveButton(android.R.string.ok, null)
                .setOnDismissListener { finish() }
                .create()
        dialog.setOnShowListener {
            (it as AlertDialog).findViewById<TextView>(android.R.id.message)?.movementMethod =
                LinkMovementMethod.getInstance()
        }
        try {
            dialog.show()
        } catch (ignored: Throwable) {}
        return false
    }

    /** Suspends rather than blocks: the binder of a manager that was just started is told of on this thread. */
    private suspend fun waitForBinder(): Boolean =
        try {
            val _ =
                withTimeout(BINDER_WAIT_MS) {
                    ShizukuStateMachine.asFlow().first { it == RUNNING }
                }
            true
        } catch (e: TimeoutCancellationException) {
            Log.event(ClientEvent(BINDER_TIMEOUT, error = ErrorClass.of(e)))
            false
        }

    /** What a yes gives is what the server has. */
    private suspend fun askedLevel(): PowerLevel =
        withContext(Dispatchers.IO) { if (liveServerKind() == ROOT) PowerLevel.ROOT else PowerLevel.ADB }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.enableOverlayProtection()

        val request = intent.permissionRequest()
        if (request == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            val hasServer = waitForBinder()
            askedBy = Shizuku.binder
            when {
                !hasServer -> {
                    if (Shizuku.binder != null) refuse(request)
                    finish()
                }
                checkSelfPermission() -> {
                    val app = installedApp(request)
                    if (app == null) {
                        refuse(request)
                        finish()
                    } else {
                        showConfirmation(request, app, askedLevel())
                    }
                }
                else -> refuse(request)
            }
        }
    }

    private suspend fun installedApp(request: PermissionRequest): ApplicationInfo? =
        withContext(Dispatchers.IO) {
            request.app { InstalledPackages.one(this@RequestPermissionActivity, it, flags = 0)?.applicationInfo }
        }

    private fun refuse(request: PermissionRequest) {
        val _ = setResult(request, allowed = false, onetime = true)
    }

    private fun showConfirmation(request: PermissionRequest, app: ApplicationInfo, level: PowerLevel) {
        val label = promptLabelHtml(app.labelOrPackage(packageManager), app.packageName)

        val binding =
            ConfirmationDialogBinding.inflate(layoutInflater).apply {
                button1.onSeenClick { grantStored(request, GrantLifetime.Permanent) }
                button2.onSeenClick { grantOneTime(request) }
                button5m.onSeenClick { grantStored(request, TemporaryGrantPreset.FIVE_MINUTES.lifetime) }
                buttonUntil.onSeenClick {
                    showGrantUntilPicker(this@RequestPermissionActivity) { lifetime ->
                        grantStored(request, lifetime)
                    }
                }
                button3.setOnClickListener {
                    refuse(request)
                    dialog.dismiss()
                }
                title.text =
                    HtmlCompat.fromHtml(
                        getString(
                            if (level == PowerLevel.ROOT) R.string.permission_warning_template_root
                            else R.string.permission_warning_template,
                            label.value,
                            getString(R.string.permission_group_description),
                        )
                    )
            }

        dialog =
            AlertDialog.Builder(this)
                .setView(binding.root)
                .setCancelable(false)
                .setOnDismissListener { finish() }
                .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.enableOverlayProtection()
        dialog.show()
        shownAtMs = SystemClock.elapsedRealtime()
        // Comes with the first frame, which a slow phone draws late.
        dialog.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) shownAtMs = SystemClock.elapsedRealtime()
        }
    }

    override fun onResume() {
        super.onResume()
        shownAtMs = SystemClock.elapsedRealtime()
    }

    /** For what allows: a prompt that comes up under a moving finger is not answered by it. */
    private fun View.onSeenClick(allow: () -> Unit) = setOnClickListener {
        if (isTooEarly(shownAtMs, tappedAtMs = SystemClock.elapsedRealtime())) {
            tooEarly?.cancel()
            tooEarly =
                Toast.makeText(this@RequestPermissionActivity, R.string.permission_too_early, Toast.LENGTH_SHORT)
                    .apply { show() }
        } else {
            allow()
        }
    }

    private suspend fun sayNotTaken() =
        withContext(Dispatchers.Main) {
            Toast.makeText(this@RequestPermissionActivity, R.string.apps_server_changed, Toast.LENGTH_LONG).show()
        }

    private fun grantStored(request: PermissionRequest, lifetime: GrantLifetime) {
        lifecycleScope.launch {
            if (GrantAuthenticator.authenticate(this@RequestPermissionActivity)) {
                withContext(Dispatchers.IO) {
                    when (lifetime) {
                        GrantLifetime.Permanent -> {
                            if (setResult(request, allowed = true, onetime = false)) {
                                RootGrants.allowedByPrompt(request.uid)
                            } else {
                                sayNotTaken()
                            }
                            RootGrants.sync()
                        }
                        is GrantLifetime.Timed -> {
                            // The server answers the app only for a grant that it made.
                            val isSameServer = Shizuku.binder == askedBy
                            if (!isSameServer || !TemporaryGrants.grant(request.uid, lifetime, request.prompt)) {
                                refuse(request)
                                sayNotTaken()
                            }
                        }
                    }
                }
                dialog.dismiss()
            }
        }
    }

    private fun grantOneTime(request: PermissionRequest) {
        lifecycleScope.launch {
            if (GrantAuthenticator.authenticate(this@RequestPermissionActivity)) {
                withContext(Dispatchers.IO) {
                    if (!setResult(request, allowed = true, onetime = true)) sayNotTaken()
                }
                dialog.dismiss()
            }
        }
    }
}

/** What the server's prompt intent carries, checked once. */
internal class PermissionRequest(val uid: Int, val prompt: PromptReply, private val packageName: String) {
    /**
     * The app that the question names: the package as it is [installed]. Null when it is not one of [uid]'s, as the
     * shell's processes can send the intent too, and would name another app than the one that gets the permission.
     */
    fun app(installed: (UserPackage) -> ApplicationInfo?): ApplicationInfo? =
        installed(UserPackage(UserId.ofUid(uid), packageName))?.takeIf { it.uid == uid }
}

// Internal: a private one would need a synthetic accessor for the activity.
internal fun Intent.permissionRequest(): PermissionRequest? {
    val uid = getIntExtra("uid", -1)
    val pid = getIntExtra("pid", -1)
    val app = IntentCompat.getParcelableExtra(this, "applicationInfo", ApplicationInfo::class.java)
    return if (uid < 0 || pid < 0 || app == null) null
    else PermissionRequest(uid, PromptReply(pid, getIntExtra("requestCode", -1)), app.packageName)
}
