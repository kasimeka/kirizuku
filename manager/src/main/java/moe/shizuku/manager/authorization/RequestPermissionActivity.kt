package moe.shizuku.manager.authorization

import android.app.Dialog
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.core.res.resolveColor
import rikka.html.text.HtmlCompat
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuManager
import rikka.shizuku.ShizukuPermission
import rikka.shizuku.protocol.PermissionDecision

class RequestPermissionActivity : AppActivity() {

    private companion object {
        const val BINDER_WAIT_MS = 5000L
        const val SHELL_UID = 2000
    }

    private lateinit var dialog: Dialog

    // A binder call rethrows whatever the server threw; the request is then left to time out on the client.
    @Suppress("TooGenericExceptionCaught")
    private fun setResult(
        requestUid: Int,
        requestPid: Int,
        requestCode: Int,
        allowed: Boolean,
        onetime: Boolean,
    ): Boolean {
        val decision =
            PermissionDecision(
                if (allowed) Allowed else Denied,
                if (onetime) OneTime else Permanent,
            )
        return try {
            ShizukuManager.dispatchPermissionConfirmationResult(requestUid, requestPid, requestCode, decision)
            true
        } catch (e: Exception) {
            Log.event(ClientEvent(PERMISSION_RESULT_FAILED, error = ErrorClass.of(e)))
            false
        }
    }

    private fun checkSelfPermission(): Boolean {
        // A server that is not the adb shell (one left running by an older build) is not limited
        // the way adb is: it can grant runtime permissions itself, whatever this check answers.
        val notAdbShell = runCatching { Shizuku.requireServer().uid }.getOrDefault(SHELL_UID) != SHELL_UID
        val permission = ShizukuPermission.checkRemote("android.permission.GRANT_RUNTIME_PERMISSIONS") == Allowed
        if (permission || notAdbShell) return true

        val icon = getDrawable(R.drawable.ic_system_icon)
        icon?.setTint(theme.resolveColor(android.R.attr.colorAccent))

        val dialog =
            MaterialAlertDialogBuilder(this)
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

    private fun waitForBinder(): Boolean {
        return runBlocking {
            try {
                withTimeout(BINDER_WAIT_MS) {
                    ShizukuStateMachine.asFlow().first { it == RUNNING }
                }
                true
            } catch (e: TimeoutCancellationException) {
                Log.event(ClientEvent(BINDER_TIMEOUT, error = ErrorClass.of(e)))
                false
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setOverlayProtection(true)

        if (!waitForBinder()) {
            finish()
            return
        }

        val uid = intent.getIntExtra("uid", -1)
        val pid = intent.getIntExtra("pid", -1)
        val requestCode = intent.getIntExtra("requestCode", -1)
        val ai = IntentCompat.getParcelableExtra(intent, "applicationInfo", ApplicationInfo::class.java)
        if (uid == -1 || pid == -1 || ai == null) {
            finish()
            return
        }
        if (!checkSelfPermission()) {
            setResult(uid, pid, requestCode, allowed = false, onetime = true)
            return
        }

        val label = loadLabel(ai)

        val binding =
            ConfirmationDialogBinding.inflate(layoutInflater).apply {
                button1.setOnClickListener {
                    grantStored(uid, pid, requestCode, GrantLifetime.Permanent)
                }
                button2.setOnClickListener { grantOneTime(uid, pid, requestCode) }
                button5m.setOnClickListener {
                    grantStored(uid, pid, requestCode, TemporaryGrantPreset.FIVE_MINUTES.lifetime)
                }
                buttonUntil.setOnClickListener {
                    showGrantUntilTimePicker(this@RequestPermissionActivity) { lifetime ->
                        grantStored(uid, pid, requestCode, lifetime)
                    }
                }
                button3.setOnClickListener {
                    setResult(uid, pid, requestCode, allowed = false, onetime = true)
                    dialog.dismiss()
                }
                title.text =
                    HtmlCompat.fromHtml(
                        getString(
                            R.string.permission_warning_template,
                            label,
                            getString(R.string.permission_group_description),
                        )
                    )
            }

        dialog =
            MaterialAlertDialogBuilder(this)
                .setView(binding.root)
                .setCancelable(false)
                .setOnDismissListener { finish() }
                .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setOverlayProtection(true)
        dialog.show()
    }

    private fun grantStored(uid: Int, pid: Int, requestCode: Int, lifetime: GrantLifetime) {
        lifecycleScope.launch {
            if (GrantAuthenticator.authenticate(this@RequestPermissionActivity)) {
                withContext(Dispatchers.IO) {
                    when (lifetime) {
                        GrantLifetime.Permanent -> {
                            val _ = setResult(uid, pid, requestCode, allowed = true, onetime = false)
                        }
                        is GrantLifetime.Timed -> {
                            val _ =
                                AuthorizationManager.grantTemporary(
                                    uid = uid,
                                    durationMs = lifetime.duration.inWholeMilliseconds,
                                    pid = pid,
                                    requestCode = requestCode,
                                )
                        }
                    }
                }
                dialog.dismiss()
            }
        }
    }

    private fun grantOneTime(uid: Int, pid: Int, requestCode: Int) {
        lifecycleScope.launch {
            if (GrantAuthenticator.authenticate(this@RequestPermissionActivity)) {
                withContext(Dispatchers.IO) { setResult(uid, pid, requestCode, allowed = true, onetime = true) }
                dialog.dismiss()
            }
        }
    }

    // Reads another app's resources, which a broken APK can fail in any way; its package name will do.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun loadLabel(ai: ApplicationInfo): CharSequence =
        try {
            ai.loadLabel(packageManager)
        } catch (e: Exception) {
            ai.packageName
        }
}
