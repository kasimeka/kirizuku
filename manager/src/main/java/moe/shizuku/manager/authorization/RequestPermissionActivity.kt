package moe.shizuku.manager.authorization

import android.app.Dialog
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.InputType
import android.text.method.LinkMovementMethod
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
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
        const val CUSTOM_DIALOG_PADDING_DP = 24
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
                button2.setOnClickListener { showTemporaryPicker(uid, pid, requestCode) }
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
        dialog.show()
    }

    private fun grantStored(uid: Int, pid: Int, requestCode: Int, lifetime: GrantLifetime) {
        lifecycleScope.launch {
            if (GrantAuthenticator.authenticate(this@RequestPermissionActivity)) {
                withContext(Dispatchers.IO) {
                    if (setResult(uid, pid, requestCode, allowed = true, onetime = false)) {
                        TemporaryGrants.record(this@RequestPermissionActivity, uid, lifetime)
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

    private fun showTemporaryPicker(uid: Int, pid: Int, requestCode: Int) {
        val presets = TemporaryGrantPreset.entries
        val labels =
            buildList {
                    add(getString(R.string.grant_dialog_button_allow_once))
                    presets.forEach { add(getString(it.labelRes())) }
                    add(getString(R.string.grant_duration_custom))
                }
                .toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.grant_duration_title)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> grantOneTime(uid, pid, requestCode)
                    in 1..presets.size -> grantStored(uid, pid, requestCode, presets[which - 1].lifetime)
                    else -> showCustomDurationDialog(uid, pid, requestCode)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCustomDurationDialog(uid: Int, pid: Int, requestCode: Int) {
        val pad = (CUSTOM_DIALOG_PADDING_DP * resources.displayMetrics.density).toInt()
        val input =
            EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                hint = getString(R.string.grant_duration_custom_hint)
            }
        val minutesButton =
            RadioButton(this).apply {
                id = android.view.View.generateViewId()
                text = getString(GrantDurationUnit.MINUTES.labelRes())
                isChecked = true
            }
        val hoursButton =
            RadioButton(this).apply {
                id = android.view.View.generateViewId()
                text = getString(GrantDurationUnit.HOURS.labelRes())
            }
        val units =
            RadioGroup(this).apply {
                orientation = RadioGroup.HORIZONTAL
                addView(minutesButton)
                addView(hoursButton)
            }
        val container =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
                addView(units)
            }

        val customDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.grant_duration_custom_title)
                .setView(container)
                .setPositiveButton(R.string.allow, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
        customDialog.setOnShowListener {
            customDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val unit =
                    if (units.checkedRadioButtonId == hoursButton.id) GrantDurationUnit.HOURS
                    else GrantDurationUnit.MINUTES
                val lifetime = parseCustomGrantLifetime(input.text?.toString().orEmpty(), unit)
                if (lifetime == null) {
                    input.error = getString(R.string.grant_duration_custom_invalid)
                    return@setOnClickListener
                }
                customDialog.dismiss()
                grantStored(uid, pid, requestCode, lifetime)
            }
        }
        customDialog.show()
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
