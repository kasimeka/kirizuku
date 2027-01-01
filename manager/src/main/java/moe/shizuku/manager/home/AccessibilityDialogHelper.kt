package moe.shizuku.manager.home

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.provider.Settings
import android.text.Spannable
import android.text.SpannableString
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Window
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbPairingAccessibilityService
import moe.shizuku.manager.adb.AdbPairingTutorialActivity
import moe.shizuku.manager.start.SettingTable
import moe.shizuku.manager.start.isDeveloperOptionsEnabled
import moe.shizuku.manager.start.putSetting
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsPage

/** The accessibility service is only asked for once the automated way is chosen. */
fun Context.showAccessibilityDialog() {
    if (ShizukuSettings.getLegacyPairing()) {
        startManualPairing()
        return
    }
    showNavigateDialog()
}

/** Needs WRITE_SECURE_SETTINGS, which a fresh install lacks; the dialog explains otherwise. */
private fun Context.ensureAccessibilityService(): Boolean {
    if (isAccessibilityEnabled()) return true

    if (
        checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED && enableAccessibilityService()
    ) {
        return true
    }

    showEnableDialog()
    return false
}

/**
 * Both reasons the switch refuses: no WRITE_SECURE_SETTINGS, and restricted settings for sideloaded apps, which cannot
 * be detected (its app-op reads the same before and after) and so is always described.
 */
private fun Context.showEnableDialog() {
    // TV Settings has no "Allow restricted settings" menu, so a TV gets only the computer-side ways.
    val television = EnvironmentUtils.isTelevision()

    if (EnvironmentUtils.isWatch()) {
        showWatchPairingDialog(
            title = getString(R.string.dialog_adb_pairing_title),
            message = getString(R.string.dialog_adb_pairing_accessibility_enable_watch),
            positive = WatchAction(R.string.enable) { SettingsPage.Accessibility.launch(this) },
            neutral =
                WatchAction(R.string.app_info) {
                    SettingsPage.ApplicationDetails.launch(this)
                },
            negative = WatchAction(R.string.auto_pair_manual) { startManualPairing() },
        )
        return
    }

    val builder =
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_adb_pairing_title)
            .setMessage(pairingEnableMessage(television))
            .setPositiveButton(R.string.enable) { _, _ ->
                SettingsPage.Accessibility.launch(this)
            }
            .setNegativeButton(R.string.auto_pair_manual) { _, _ -> startManualPairing() }
    if (!television) {
        builder.setNeutralButton(R.string.app_info) { _, _ ->
            SettingsPage.ApplicationDetails.launch(this)
        }
    }
    builder.show()
}

/** What the dialog says, in order. A granted permission is not what keeps the service off. */
internal fun pairingHelp(isGranted: Boolean, isTelevision: Boolean, sdk: Int): List<Int> =
    listOfNotNull(
        R.string.dialog_adb_pairing_accessibility_enable,
        R.string.dialog_adb_pairing_accessibility_grant.takeIf { !isGranted },
        R.string.dialog_adb_pairing_advanced_protection.takeIf { sdk > Build.VERSION_CODES.BAKLAVA },
        if (isTelevision) R.string.dialog_adb_pairing_accessibility_permission_tv
        else R.string.dialog_adb_pairing_accessibility_permission,
    )

private fun Context.pairingHelpText(@StringRes id: Int, command: String): String =
    when (id) {
        // The installed name: a hidden copy differs from the build's.
        R.string.dialog_adb_pairing_accessibility_grant -> getString(id, packageName)
        R.string.dialog_adb_pairing_accessibility_permission_tv -> getString(id).replace("^1", command)
        else -> getString(id).replace("^1", "ACCESS_RESTRICTED_SETTINGS").replace("^2", command)
    }

/** Not TextUtils.expandTemplate, which throws on a placeholder a translation carried over by mistake. */
private fun Context.pairingEnableMessage(television: Boolean): CharSequence {
    val command = "adb shell cmd appops set $packageName ACCESS_RESTRICTED_SETTINGS allow"
    val isGranted = checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
    val text =
        pairingHelp(isGranted, television, Build.VERSION.SDK_INT).joinToString("\n\n") { pairingHelpText(it, command) }

    return SpannableString(text).apply {
        val start = indexOf(command)
        if (start >= 0) {
            setSpan(
                TypefaceSpan("monospace"),
                start,
                start + command.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }
}

private fun Context.showNavigateDialog() {
    val isTelevision = EnvironmentUtils.isTelevision() && EnvironmentUtils.isTlsSupported()

    if (EnvironmentUtils.isWatch()) {
        showWatchPairingDialog(
            title = getString(R.string.dialog_adb_pairing_title),
            message = getString(R.string.auto_pair_instructions_watch),
            positive = WatchAction(R.string.automatic) { startAutomaticPairing() },
            negative = WatchAction(R.string.auto_pair_manual) { startManualPairing() },
        )
        return
    }

    MaterialAlertDialogBuilder(this)
        .setTitle(R.string.dialog_adb_pairing_title)
        .setMessage(
            if (isTelevision) R.string.dialog_adb_pairing_accessibility_navigate else R.string.auto_pair_instructions
        )
        .setPositiveButton(R.string.automatic) { _, _ -> startAutomaticPairing() }
        .setNegativeButton(R.string.auto_pair_manual) { _, _ -> startManualPairing() }
        .show()
}

private fun Context.startAutomaticPairing() {
    // "ADB without Developer options" may have hidden the screen this opens.
    if (!isDeveloperOptionsEnabled()) {
        Toast.makeText(
                this,
                getString(R.string.toast_developer_options_required),
                Toast.LENGTH_LONG,
            )
            .show()
        return
    }

    if (ensureAccessibilityService()) {
        SettingsPage.Developer.HighlightWirelessDebugging.launch(this)
        // An already-connected service gets no new bind; one not yet connected ignores this and drives on bind.
        AdbPairingAccessibilityService.drive()
    }
}

private fun Context.startManualPairing() {
    if (ShizukuSettings.getLegacyPairing()) {
        // The tutorial asks for discovery's permissions first.
        val _ = runCatching {
            startActivity(AdbPairingTutorialActivity.inAppPairingIntent(this))
        }
        return
    }

    val _ = runCatching {
        startActivity(Intent(this, AdbPairingTutorialActivity::class.java))
    }
}

private class WatchAction(val labelRes: Int, val onClick: () -> Unit)

/**
 * The Material dialog on a round watch leaves the message one line tall; this scrolls in a square inside the circle.
 */
// A dialog's content view has no parent to inflate against.
@SuppressLint("InflateParams")
private fun Context.showWatchPairingDialog(
    title: String,
    message: String,
    positive: WatchAction,
    negative: WatchAction,
    neutral: WatchAction? = null,
) {
    val view = LayoutInflater.from(this).inflate(R.layout.dialog_watch_pairing, null)
    view.findViewById<TextView>(R.id.title).text = title
    view.findViewById<TextView>(R.id.message).text = message

    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setContentView(view)
    dialog.setCanceledOnTouchOutside(false)

    fun bind(id: Int, action: WatchAction?) {
        val button = view.findViewById<MaterialButton>(id)
        if (action == null) {
            button.isVisible = false
        } else {
            button.text = getString(action.labelRes)
            button.setOnClickListener {
                dialog.dismiss()
                action.onClick()
            }
        }
    }
    bind(R.id.positive, positive)
    bind(R.id.neutral, neutral)
    bind(R.id.negative, negative)

    dialog.show()

    val metrics = resources.displayMetrics
    val side = (minOf(metrics.widthPixels, metrics.heightPixels) - 48 * metrics.density).toInt()
    dialog.window?.apply {
        setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        setGravity(Gravity.CENTER)
        setLayout(side, side)
    }
}

fun Context.isAccessibilityEnabled(): Boolean {
    val accessibilityServiceName = "$packageName/${AdbPairingAccessibilityService::class.java.canonicalName}"
    return getEnabledAccessibilityServices()?.any { it.equals(accessibilityServiceName) } ?: false
}

private fun Context.getEnabledAccessibilityServices(): List<String>? {
    val enabledServices =
        Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
    return enabledServices?.split(":")?.filter(String::isNotEmpty)
}

private fun Context.enableAccessibilityService(): Boolean {
    if (isAccessibilityEnabled()) return true

    val accessibilityServiceName = "$packageName/${AdbPairingAccessibilityService::class.java.canonicalName}"
    val enabledServices = getEnabledAccessibilityServices()
    val newServices =
        if (enabledServices.isNullOrEmpty()) {
            accessibilityServiceName
        } else {
            enabledServices.joinToString(":") + ":$accessibilityServiceName"
        }

    AdbPairingAccessibilityService.noteAppEnabledService()
    // Refused, it reads as off below.
    val _ = putSetting(SettingTable.SECURE, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, newServices)

    return isAccessibilityEnabled().also { enabled ->
        if (!enabled) AdbPairingAccessibilityService.clearAppEnabledService()
    }
}
