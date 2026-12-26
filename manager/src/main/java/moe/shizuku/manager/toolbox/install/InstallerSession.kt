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

sealed interface InstallerPhase {
    data object Idle : InstallerPhase

    data class Running(val stopRequested: Boolean) : InstallerPhase
}

class InstallerSession(
    private val store: InstallerOptionsStore,
    private val installer: PackageInstall = ShellPackageInstall,
) {
    var options: AppInstall.Options = store.load().copy(referrer = null)
        private set

    var packages: List<ChosenPackage> = emptyList()
        private set

    var unread: List<String> = emptyList()
        private set

    var results: List<PackageResult> = emptyList()
        private set

    var lastOptions: AppInstall.Options? = null
        private set

    var phase: InstallerPhase = InstallerPhase.Idle
        private set

    val running: Boolean
        get() = phase is InstallerPhase.Running

    fun changeOptions(next: AppInstall.Options) {
        options = next
        store.save(next.copy(referrer = null))
    }

    fun replace(packages: List<ChosenPackage>, unread: List<String> = emptyList()) {
        if (running) return
        this.packages = packages
        this.unread = unread
        results = emptyList()
    }

    fun append(packages: List<ChosenPackage>, unread: List<String> = emptyList()) {
        if (running) return
        this.packages = this.packages + packages
        this.unread = this.unread + unread
        results = emptyList()
    }

    fun remove(id: String) {
        if (running) return
        packages = packages.filterNot { it.id == id }
        results = emptyList()
    }

    fun cancel() {
        val current = phase
        if (current is InstallerPhase.Running) phase = current.copy(stopRequested = true)
    }

    suspend fun install(onUpdate: () -> Unit = {}) {
        if (running || packages.isEmpty()) return
        phase = InstallerPhase.Running(stopRequested = false)
        val applied = options
        lastOptions = applied
        val done = ArrayList<PackageResult>()
        results = emptyList()
        onUpdate()
        try {
            for (chosen in packages) {
                val current = phase
                if (current is InstallerPhase.Running && current.stopRequested) break
                var collected = ""
                val outcome = installer.install(chosen.path, applied) { collected += it }
                done +=
                    PackageResult(
                        id = chosen.id,
                        name = chosen.name,
                        path = chosen.path,
                        outcome = outcome,
                        output = collected,
                    )
                results = done.toList()
                onUpdate()
            }
        } finally {
            phase = InstallerPhase.Idle
            onUpdate()
        }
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
