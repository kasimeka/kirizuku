package moe.shizuku.manager.ext.api

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.net.toUri
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.files.UserStoragePath
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.toolbox.install.AppInstall
import moe.shizuku.manager.toolbox.install.ChosenPackage
import moe.shizuku.manager.toolbox.install.InstallInbox
import moe.shizuku.manager.toolbox.install.InstallLocation
import moe.shizuku.manager.toolbox.install.InstallUser
import moe.shizuku.manager.toolbox.install.InstallUserChoice
import moe.shizuku.manager.toolbox.install.PackageInspect
import moe.shizuku.manager.toolbox.install.PackageResult
import moe.shizuku.manager.toolbox.install.PreferencesInstallerOptionsStore
import moe.shizuku.manager.toolbox.install.ShellPackageInstall
import moe.shizuku.manager.toolbox.install.copyToCache
import moe.shizuku.manager.toolbox.install.displayName
import moe.shizuku.manager.toolbox.install.installUserChoices
import moe.shizuku.manager.toolbox.install.mayInstallFrom
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.utils.OwnedJobs
import moe.shizuku.manager.utils.WithoutRoot
import rikka.shizuku.Shizuku

private const val PACKAGES_MAX = 256
private const val JOBS_MAX = 8
private const val HANDED_OUT_MAX = 1_024
private const val PERMISSIONS_MAX = 1_024
private const val REFERRER_LENGTH_MAX = 2_048
private const val DEXOPT_FILTER_LENGTH_MAX = 64

/** One batch of packages; each is installed whole before a cancel is looked at. */
private class InstallJob(private val chosen: List<ChosenPackage>, private val options: AppInstall.Options) {
    sealed interface State {
        val results: List<PackageResult>

        data class Running(override val results: List<PackageResult>) : State

        data class Done(override val results: List<PackageResult>) : State

        data class Cancelled(override val results: List<PackageResult>) : State
    }

    @Volatile private var cancelled = false

    /** What the user allowed was for this server. */
    private val server = Shizuku.binder

    private val changes = Changes()

    @Volatile
    var state: State = State.Running(emptyList())
        private set(value) {
            field = value
            changes.mark()
        }

    val followed = Followed.Changing(changes) { state !is State.Running }

    fun cancel() {
        cancelled = true
    }

    fun run() {
        val results = ArrayList<PackageResult>()
        for (chosenPackage in chosen) {
            if (cancelled || Shizuku.binder !== server) break
            val output = StringBuilder()
            val outcome = blocking {
                ShellPackageInstall.install(chosenPackage.path, options) { output.append(it) }
            }
            results +=
                PackageResult(chosenPackage.id, chosenPackage.name, chosenPackage.path, outcome, output.toString())
            state = State.Running(results.toList())
        }
        state = if (results.size < chosen.size) State.Cancelled(results.toList()) else State.Done(results.toList())
    }
}

internal fun installerApi(
    app: Context,
    startServer: (byUser: Boolean) -> Unit = { ShizukuReceiverStarter.start(app, userInitiated = it) },
    isAllowed: (CallContext) -> Boolean = {
        ExtensionHost.permissions(app).check(it.extensionId, Capability.INSTALLER, it.level)
    },
): ApiNamespace {
    val handedOut = HandedOut()
    val store by lazy { PreferencesInstallerOptionsStore() }
    val jobs = OwnedJobs<InstallJob>(JOBS_MAX) { it.state !is InstallJob.State.Running }
    return apiNamespace("installer") {
        on("options") { store.load().lua() }
        on("save_options") {
            store.save(args.installOptions().copy(referrer = null))
            LuaValue.Nil
        }
        on("users") {
            val users = runCatching { Users.all() }.getOrDefault(emptyList())
            installUserChoices(users, UserId.self()).lua { choice ->
                when (choice) {
                    InstallUserChoice.Current -> record("user" to InstallUser.Current.lua())
                    InstallUserChoice.All -> record("user" to InstallUser.All.lua())
                    is InstallUserChoice.Other ->
                        record(
                            "user" to InstallUser.Id(choice.appUser.id).lua(),
                            "name" to choice.appUser.name?.lua(),
                        )
                }
            }
        }
        on("take_inbox") {
            InstallInbox.take()?.let { waiting ->
                handedOut.add(owner, waiting.paths)
                record(
                    "packages" to
                        waiting.paths.lua { path ->
                            record("path" to path.lua(), "name" to path.substringAfterLast('/').lua())
                        },
                    "unread" to waiting.unread.lua { it.lua() },
                )
            } ?: LuaValue.Nil
        }
        on("stage") {
            val picked =
                args.texts("uris", PACKAGES_MAX).onEach { uri ->
                    if (uri !in context.pickedUris) refuse(ApiErrorCode.DENIED, "'uris' has one the user did not pick")
                }
            val staged = picked.mapIndexed { index, uri -> stage(app, uri, "package-${index + 1}.apk") }
            handedOut.add(owner, staged.mapNotNull { it.path })
            record(
                "packages" to
                    staged.filter { it.path != null }.lua { record("path" to it.path?.lua(), "name" to it.name.lua()) },
                "unread" to staged.filter { it.path == null }.lua { it.name.lua() },
            )
        }
        on("inspect") {
            // The server reads it, which the user was not asked about yet.
            if (!handedOut.has(owner, args.path("path").value) && !isAllowed(context)) {
                refuse(
                    ApiErrorCode.DENIED,
                    "only packages that were picked or handed over, before an install is allowed",
                )
            }
            inspect(app, args.installPath(app) { handedOut.has(owner, it) })
        }
        on("start_server") {
            // A hook's start is held back by a stop, as every start that the user did not ask for.
            startServer(context.hasScreen)
            LuaValue.Nil
        }
        on("start") {
            val chosen =
                args.records("packages", PACKAGES_MAX).map { entry ->
                    val path = entry.installPath(app) { handedOut.has(owner, it) }
                    ChosenPackage(
                        id = path,
                        path = path,
                        name = entry.textOrNull("name") ?: path.substringAfterLast('/'),
                    )
                }
            if (chosen.isEmpty()) refuse(ApiErrorCode.INVALID, "'packages' must name at least one package")
            val options = args.recordOrNull("options")?.installOptions() ?: store.load()
            requireShizuku()
            val job = InstallJob(chosen, options)
            val id = jobs.add(owner, job) ?: refuse(ApiErrorCode.BUSY, "$JOBS_MAX installs run already")
            thread(name = "kiri-install-$id", isDaemon = true, block = WithoutRoot.carried(job::run))
            record("job" to id.lua())
        }
        onFollowed("job", { jobs.find(owner, args.jobId())?.followed }) {
            val job = jobs.find(owner, args.jobId()) ?: refuse(ApiErrorCode.NOT_FOUND, "no such job")
            val state = job.state
            record(
                "state" to
                    when (state) {
                        is InstallJob.State.Running -> "running"
                        is InstallJob.State.Done -> "done"
                        is InstallJob.State.Cancelled -> "cancelled"
                    }.lua(),
                "results" to state.results.lua { resultRecord(app, it) },
            )
        }
        on("cancel") {
            val job = jobs.find(owner, args.jobId()) ?: refuse(ApiErrorCode.NOT_FOUND, "no such job")
            job.cancel()
            LuaValue.Nil
        }
        on("open_app") {
            val packageName = args.packageName("package_name").value
            val intent =
                app.launcherIntent(packageName) ?: refuse(ApiErrorCode.NOT_FOUND, "$packageName has nothing to open")
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            LuaValue.Nil
        }
    }
}

/** The last packages that the extensions were given to look at. */
private class HandedOut {
    private val paths = AtomicReference(emptyList<Pair<String, String>>())

    fun add(owner: String, given: List<String>) {
        val _ = paths.updateAndGet { before -> (before + given.map { owner to it }).takeLast(HANDED_OUT_MAX) }
    }

    fun has(owner: String, path: String): Boolean = (owner to path) in paths.get()
}

private fun ApiArgs.installPath(app: Context, isHandedOut: (String) -> Boolean): String {
    val path = path("path").value
    if (UserStoragePath.ofOther(path, UserId.self()) != null && !isHandedOut(path)) {
        refuse(ApiErrorCode.DENIED, "$path is another user's, and was not handed over")
    }
    return if (mayInstallFrom(app, path)) path else refuse(ApiErrorCode.DENIED, "$path belongs to this app")
}

private class Staged(val name: String, val path: String?)

private fun stage(app: Context, raw: String, fallbackName: String): Staged {
    val uri = raw.toUri()
    val name = displayName(app, uri) ?: fallbackName
    val path =
        if (isShizukuRunning()) {
            runCatching { app.contentResolver.openInputStream(uri)?.use { blocking { AppInstall.stage(it, name) } } }
                .getOrNull()
        } else {
            copyToCache(app, uri, name)
        }
    return Staged(name, path)
}

private fun inspect(app: Context, path: String): LuaValue {
    val details =
        blocking { PackageInspect.read(app, path) }
            ?: refuse(ApiErrorCode.UNSUPPORTED, "${path.substringAfterLast('/')} is not a package Android can read")
    val installed = if (isShizukuRunning()) blocking { PackageInspect.installed(details.packageName) } else null
    return record(
        "title" to PackageInspect.title(details, "").lua(),
        "label" to details.label?.lua(),
        "package_name" to details.packageName.lua(),
        "version_name" to details.versionName?.lua(),
        "version_code" to details.versionCode.lua(),
        "target_sdk" to details.targetSdk.lua(),
        "android_name" to PackageInspect.androidName(details.targetSdk).takeIf { it.isNotEmpty() }?.lua(),
        "permissions" to details.permissions.take(PERMISSIONS_MAX).lua { it.lua() },
        "installed" to
            installed?.let {
                record("version_name" to it.versionName?.lua(), "version_code" to it.versionCode?.lua())
            },
    )
}

private fun resultRecord(app: Context, result: PackageResult): LuaValue {
    val packageName = runCatching { blocking { PackageInspect.read(app, result.path) } }.getOrNull()?.packageName
    val outcome = result.outcome
    val verdict =
        when (outcome) {
            is AppInstall.Outcome.Done -> "installed"
            is AppInstall.Outcome.Failed -> "failed"
        }
    val canOpen = packageName != null && app.launcherIntent(packageName) != null
    return record(
        "state" to verdict.lua(),
        "can_open" to canOpen.takeIf { outcome is AppInstall.Outcome.Done }?.lua(),
        "message" to (outcome as? AppInstall.Outcome.Failed)?.message?.lua(),
        "path" to result.path.lua(),
        "name" to result.name.lua(),
        "package_name" to packageName?.lua(),
        "flags" to outcome.flags.lua { it.lua() },
        "output" to result.output.withoutVerdicts().lua(),
    )
}

/** What `pm` printed besides the verdict, which has its own field. */
private fun String.withoutVerdicts(): String =
    lines().filterNot { it.startsWith("Success") || it.startsWith("Failure") }.joinToString("\n").trim()

private fun Context.launcherIntent(packageName: String): Intent? =
    packageManager.getLaunchIntentForPackage(packageName)
        ?: packageManager.getLeanbackLaunchIntentForPackage(packageName)

private fun InstallUser.lua(): LuaValue =
    when (this) {
        InstallUser.Current -> record("kind" to "current".lua())
        InstallUser.All -> record("kind" to "all".lua())
        is InstallUser.Id -> record("kind" to "one".lua(), "id" to id.value.lua())
    }

private enum class UserKind {
    CURRENT,
    ALL,
    ONE,
}

private fun ApiArgs.installUser(): InstallUser {
    val user = recordOrNull("user") ?: return InstallUser.Current
    return when (user.choice("kind", UserKind.entries) { it.name.lowercase() }) {
        UserKind.CURRENT -> InstallUser.Current
        UserKind.ALL -> InstallUser.All
        UserKind.ONE -> InstallUser.Id(UserId(user.int("id", 0..Int.MAX_VALUE)))
    }
}

private fun AppInstall.Options.lua(): LuaValue =
    record(
        "sdk" to Build.VERSION.SDK_INT.lua(),
        "replace" to replace.lua(),
        "grant_all" to grantAll.lua(),
        "allow_test" to allowTest.lua(),
        "keep_running" to keepRunning.lua(),
        "skip_verification" to skipVerification.lua(),
        "bypass_low_target_sdk" to bypassLowTargetSdk.lua(),
        "instant" to instant.lua(),
        "rollback" to rollback.lua(),
        "ignore_dexopt_profile" to ignoreDexoptProfile.lua(),
        "user" to user.lua(),
        "location" to location.name.lowercase().lua(),
        "dexopt_filter" to dexoptFilter?.lua(),
        "installer_package" to installerPackage?.lua(),
        "referrer" to referrer?.lua(),
    )

private val DEXOPT_FILTER = Regex("[a-z-]+")

private fun ApiArgs.installOptions(): AppInstall.Options =
    AppInstall.Options(
        replace = flagOrNull("replace") ?: true,
        grantAll = flagOrNull("grant_all") == true,
        allowTest = flagOrNull("allow_test") == true,
        keepRunning = flagOrNull("keep_running") == true,
        skipVerification = flagOrNull("skip_verification") == true,
        bypassLowTargetSdk = flagOrNull("bypass_low_target_sdk") == true,
        instant = flagOrNull("instant") == true,
        rollback = flagOrNull("rollback") == true,
        ignoreDexoptProfile = flagOrNull("ignore_dexopt_profile") == true,
        user = installUser(),
        location = choiceOrNull("location", InstallLocation.entries) { it.name.lowercase() } ?: InstallLocation.Auto,
        dexoptFilter =
            textOrNull("dexopt_filter", DEXOPT_FILTER_LENGTH_MAX)?.also {
                if (!DEXOPT_FILTER.matches(it)) refuse(ApiErrorCode.INVALID, "'dexopt_filter' is no compiler filter")
            },
        installerPackage = if (raw("installer_package") == null) null else packageName("installer_package").value,
        referrer = textOrNull("referrer", REFERRER_LENGTH_MAX),
    )
