package moe.shizuku.manager.toolbox.install

import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.File
import moe.shizuku.manager.ShizukuSettings

interface InstallerOptionsStore {
    fun load(): AppInstall.Options

    fun save(options: AppInstall.Options)
}

data class ChosenPackage(val id: String, val path: String, val name: String)

data class PackageResult(
    val id: String,
    val name: String,
    val path: String,
    val outcome: AppInstall.Outcome,
    val output: String,
)

fun interface PackageInstall {
    suspend fun install(
        path: String,
        options: AppInstall.Options,
        onOutput: (String) -> Unit,
    ): AppInstall.Outcome
}

val ShellPackageInstall = PackageInstall { path, options, onOutput ->
    val local = File(path)
    val readable = local.isFile && local.canRead()
    val staged =
        if (shouldStageForShell(path, readable)) {
            local.inputStream().use { AppInstall.stage(it, local.name) }
        } else {
            null
        }
    try {
        AppInstall.install(staged ?: path, options, onOutput)
    } finally {
        if (staged != null) AppInstall.unstage(staged)
    }
}

class PreferencesInstallerOptionsStore(private val preferences: SharedPreferences = ShizukuSettings.getPreferences()) :
    InstallerOptionsStore {

    override fun load(): AppInstall.Options =
        AppInstall.Options(
            replace = preferences.getBoolean(KEY_REPLACE, true),
            grantAll = preferences.getBoolean(KEY_GRANT_ALL, false),
            allowTest = preferences.getBoolean(KEY_ALLOW_TEST, false),
            keepRunning = preferences.getBoolean(KEY_KEEP_RUNNING, false),
            skipVerification = preferences.getBoolean(KEY_SKIP_VERIFICATION, false),
            bypassLowTargetSdk = preferences.getBoolean(KEY_BYPASS_SDK, false),
            user = InstallUser.parse(preferences.getString(KEY_USER, null)) ?: InstallUser.Current,
            location = InstallLocation.fromStored(preferences.getInt(KEY_LOCATION, 0)),
            installerPackage = preferences.getString(KEY_INSTALLER_PACKAGE, null)?.ifBlank { null },
            instant = preferences.getBoolean(KEY_INSTANT, false),
            rollback = preferences.getBoolean(KEY_ROLLBACK, false),
            ignoreDexoptProfile = preferences.getBoolean(KEY_IGNORE_DEXOPT, false),
            dexoptFilter = preferences.getString(KEY_DEXOPT, null)?.ifBlank { null },
            referrer = null,
        )

    override fun save(options: AppInstall.Options) {
        preferences.edit {
            putBoolean(KEY_REPLACE, options.replace)
            putBoolean(KEY_GRANT_ALL, options.grantAll)
            putBoolean(KEY_ALLOW_TEST, options.allowTest)
            putBoolean(KEY_KEEP_RUNNING, options.keepRunning)
            putBoolean(KEY_SKIP_VERIFICATION, options.skipVerification)
            putBoolean(KEY_BYPASS_SDK, options.bypassLowTargetSdk)
            putString(KEY_USER, options.user.pmValue())
            putInt(KEY_LOCATION, options.location.stored())
            putString(KEY_INSTALLER_PACKAGE, options.installerPackage)
            putBoolean(KEY_INSTANT, options.instant)
            putBoolean(KEY_ROLLBACK, options.rollback)
            putBoolean(KEY_IGNORE_DEXOPT, options.ignoreDexoptProfile)
            putString(KEY_DEXOPT, options.dexoptFilter)
        }
    }

    companion object {
        const val KEY_REPLACE = "install_replace"
        const val KEY_GRANT_ALL = "install_grant_all"
        const val KEY_ALLOW_TEST = "install_allow_test"
        const val KEY_KEEP_RUNNING = "install_keep_running"
        const val KEY_SKIP_VERIFICATION = "install_skip_verification"
        const val KEY_BYPASS_SDK = "install_bypass_sdk"
        const val KEY_USER = "install_user"
        const val KEY_LOCATION = "install_location"
        const val KEY_INSTALLER_PACKAGE = "install_installer_package"
        const val KEY_INSTANT = "install_instant"
        const val KEY_ROLLBACK = "install_rollback"
        const val KEY_IGNORE_DEXOPT = "install_ignore_dexopt"
        const val KEY_DEXOPT = "install_dexopt_filter"
    }
}
