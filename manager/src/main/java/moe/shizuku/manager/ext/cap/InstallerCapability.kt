package moe.shizuku.manager.ext.cap

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.toolbox.install.AppInstall
import moe.shizuku.manager.toolbox.install.ChosenPackage
import moe.shizuku.manager.toolbox.install.InstallLocation
import moe.shizuku.manager.toolbox.install.InstallUser
import moe.shizuku.manager.toolbox.install.InstallUserChoice
import moe.shizuku.manager.toolbox.install.InstallerSession
import moe.shizuku.manager.toolbox.install.PackageInspect
import moe.shizuku.manager.toolbox.install.PreferencesInstallerOptionsStore
import moe.shizuku.manager.toolbox.install.installUserChoices
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Capability provider for `installer` APK/bundle staging, inspection, options, and batch installation. */
class InstallerCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.INSTALLER
    override val sliceName: String = "installer"

    private val optionsStore by lazy { PreferencesInstallerOptionsStore() }
    private val nextJobId = AtomicInteger(1)
    private val jobs = ConcurrentHashMap<Int, InstallerSession>()

    override fun requiresRuntimeGrant(method: String): Boolean =
        method in setOf("start_install", "start_shizuku")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "load_options" -> optionsToLua(optionsStore.load())
            "save_options" -> {
                optionsStore.save(optionsFromMap(m))
                LuaValue.Bool(true)
            }
            "list_users" -> {
                val self = UserId.self()
                val users = runCatching { Users.all() }.getOrDefault(emptyList())
                val choices = installUserChoices(users, self)
                LuaValue.Array(
                    choices.map { choice ->
                        when (choice) {
                            InstallUserChoice.Current ->
                                LuaValue.map("id" to LuaValue.of("current"), "label" to LuaValue.of("This user"))
                            InstallUserChoice.All ->
                                LuaValue.map("id" to LuaValue.of("all"), "label" to LuaValue.of("All users"))
                            is InstallUserChoice.Other ->
                                LuaValue.map(
                                    "id" to LuaValue.of(choice.appUser.id.value.toString()),
                                    "label" to
                                        LuaValue.of(choice.appUser.name ?: choice.appUser.id.value.toString()),
                                )
                        }
                    }
                )
            }
            "consume_pending_launch" -> {
                val pending = pendingLaunch.getAndSet(null) ?: return LuaValue.Nil
                LuaValue.map(
                    "paths" to LuaValue.Array(pending.first.map(LuaValue::Str)),
                    "unread" to LuaValue.Array(pending.second.map(LuaValue::Str)),
                )
            }
            "stage_uris" -> {
                val uris = m["uris"].asArrayOrNull().orEmpty().mapNotNull { it.asStrOrNull() }
                val staged = mutableListOf<LuaValue>()
                val unread = mutableListOf<LuaValue>()
                uris.forEachIndexed { idx, rawUri ->
                    val uri = runCatching { rawUri.toUri() }.getOrNull()
                    if (uri == null) {
                        unread.add(LuaValue.of(rawUri))
                        return@forEachIndexed
                    }
                    val name = queryName(uri) ?: "package-${idx + 1}.apk"
                    val path =
                        runCatching {
                                context.contentResolver.openInputStream(uri)?.use { input ->
                                    runBlocking { AppInstall.stage(input, name) }
                                }
                            }
                            .getOrNull()
                    if (path != null) {
                        staged.add(
                            LuaValue.map(
                                "id" to LuaValue.of("${System.nanoTime()}-$idx"),
                                "path" to LuaValue.of(path),
                                "name" to LuaValue.of(name),
                            )
                        )
                    } else {
                        unread.add(LuaValue.of(name))
                    }
                }
                LuaValue.map("packages" to LuaValue.Array(staged), "unread" to LuaValue.Array(unread))
            }
            "cleanup_staged" -> {
                val paths = m["paths"].asArrayOrNull().orEmpty().mapNotNull { it.asStrOrNull() }
                paths.forEach { path ->
                    val _ = runCatching {
                        val file = File(path)
                        if (file.exists() && path.startsWith(context.cacheDir.absolutePath)) {
                            file.delete()
                        }
                    }
                }
                LuaValue.Bool(true)
            }
            "inspect" -> {
                val path = m["path"].asStrOrNull() ?: return LuaValue.map("status" to LuaValue.of("unreadable"))
                val checkInstalled = m["check_installed"].asBoolOrNull() ?: true
                val details = runCatching { runBlocking { PackageInspect.read(context, path) } }.getOrNull()
                    ?: return LuaValue.map("status" to LuaValue.of("unreadable"))
                val installed =
                    if (checkInstalled && ShizukuStateMachine.isRunning()) {
                        runCatching { runBlocking { PackageInspect.installed(details.packageName) } }.getOrNull()
                    } else {
                        null
                    }
                LuaValue.map(
                    "status" to LuaValue.of("ready"),
                    "details" to
                        LuaValue.map(
                            "title" to LuaValue.of(PackageInspect.title(details, "")),
                            "label" to LuaValue.of(details.label.orEmpty()),
                            "package_name" to LuaValue.of(details.packageName),
                            "version_name" to LuaValue.of(details.versionName ?: "-"),
                            "version_code" to LuaValue.of(details.versionCode),
                            "target_sdk" to LuaValue.of(details.targetSdk),
                            "android_name" to LuaValue.of(PackageInspect.androidName(details.targetSdk)),
                            "permissions" to LuaValue.Array(details.permissions.map(LuaValue::Str)),
                        ),
                    "installed" to
                        if (installed != null) {
                            LuaValue.map(
                                "version_name" to LuaValue.of(installed.versionName ?: "-"),
                                "version_code" to LuaValue.of(installed.versionCode ?: 0L),
                            )
                        } else {
                            LuaValue.Nil
                        },
                )
            }
            "start_shizuku" -> {
                ShizukuReceiverStarter.start(context, userInitiated = true)
                LuaValue.Bool(true)
            }
            "start_install" -> {
                val packages =
                    m["packages"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                        val pm = entry.asMapOrNull() ?: return@mapNotNull null
                        val id = pm["id"].asStrOrNull() ?: return@mapNotNull null
                        val path = pm["path"].asStrOrNull() ?: return@mapNotNull null
                        val name = pm["name"].asStrOrNull() ?: File(path).name
                        ChosenPackage(id = id, path = path, name = name)
                    }
                val opts = m["options"].asMapOrNull()?.let(::optionsFromMap) ?: optionsStore.load()
                val session = InstallerSession(optionsStore)
                session.replace(packages)
                session.changeOptions(opts)
                val jobId = nextJobId.getAndIncrement()
                jobs[jobId] = session
                thread(name = "kiri-install-$jobId") { runBlocking { session.install() } }
                LuaValue.map("job_id" to LuaValue.of(jobId))
            }
            "install_status" -> {
                val jobId = m["job_id"].asIntOrNull() ?: return LuaValue.map("running" to LuaValue.Bool(false))
                val session = jobs[jobId] ?: return LuaValue.map("running" to LuaValue.Bool(false))
                LuaValue.map(
                    "running" to LuaValue.Bool(session.running),
                    "results" to
                        LuaValue.Array(
                            session.results.map { res ->
                                val outcome = res.outcome
                                val pkgName =
                                    runCatching { runBlocking { PackageInspect.read(context, res.path) }?.packageName }
                                        .getOrNull()
                                val canOpen =
                                    outcome is AppInstall.Outcome.Done &&
                                        pkgName != null &&
                                        launcherIntent(pkgName) != null
                                LuaValue.map(
                                    "id" to LuaValue.of(res.id),
                                    "name" to LuaValue.of(res.name),
                                    "path" to LuaValue.of(res.path),
                                    "ok" to LuaValue.Bool(outcome is AppInstall.Outcome.Done),
                                    "error" to
                                        if (outcome is AppInstall.Outcome.Failed) {
                                            LuaValue.of(outcome.message)
                                        } else {
                                            LuaValue.Nil
                                        },
                                    "flags" to LuaValue.Array(outcome.flags.map(LuaValue::Str)),
                                    "output" to LuaValue.of(cleanOutput(res.output)),
                                    "package_name" to (pkgName?.let(LuaValue::Str) ?: LuaValue.Nil),
                                    "can_open" to LuaValue.Bool(canOpen),
                                )
                            }
                        ),
                )
            }
            "cancel_install" -> {
                val jobId = m["job_id"].asIntOrNull() ?: return LuaValue.Bool(false)
                val session = jobs[jobId] ?: return LuaValue.Bool(false)
                session.cancel()
                LuaValue.Bool(true)
            }
            "open_app" -> {
                val pkg = m["package_name"].asStrOrNull() ?: return LuaValue.Bool(false)
                val intent = launcherIntent(pkg) ?: return LuaValue.Bool(false)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                LuaValue.Bool(
                    runCatching {
                            context.startActivity(intent)
                            true
                        }
                        .getOrDefault(false)
                )
            }
            else -> throw IllegalArgumentException("unknown installer method: $method")
        }
    }

    private fun launcherIntent(pkg: String): Intent? {
        val pm = context.packageManager
        return pm.getLaunchIntentForPackage(pkg) ?: pm.getLeanbackLaunchIntentForPackage(pkg)
    }

    private fun queryName(uri: Uri): String? =
        runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }
            .getOrNull()

    private fun cleanOutput(raw: String): String =
        raw.lines()
            .filterNot { line -> line.startsWith("Success") || line.startsWith("Failure") }
            .joinToString("\n")
            .trim()

    private fun optionsToLua(opts: AppInstall.Options): LuaValue =
        LuaValue.map(
            "sdk" to LuaValue.of(Build.VERSION.SDK_INT),
            "replace" to LuaValue.Bool(opts.replace),
            "grant_all" to LuaValue.Bool(opts.grantAll),
            "allow_test" to LuaValue.Bool(opts.allowTest),
            "keep_running" to LuaValue.Bool(opts.keepRunning),
            "skip_verification" to LuaValue.Bool(opts.skipVerification),
            "bypass_low_target_sdk" to LuaValue.Bool(opts.bypassLowTargetSdk),
            "instant" to LuaValue.Bool(opts.instant),
            "rollback" to LuaValue.Bool(opts.rollback),
            "ignore_dexopt_profile" to LuaValue.Bool(opts.ignoreDexoptProfile),
            "user" to LuaValue.of(opts.user.pmValue()),
            "location" to LuaValue.of(opts.location.pmValue() ?: "auto"),
            "dexopt" to LuaValue.of(opts.dexoptFilter.orEmpty()),
            "installer_package" to LuaValue.of(opts.installerPackage.orEmpty()),
            "referrer" to LuaValue.of(opts.referrer.orEmpty()),
        )

    private fun optionsFromMap(m: Map<String, LuaValue>): AppInstall.Options =
        AppInstall.Options(
            replace = m["replace"].asBoolOrNull() ?: true,
            grantAll = m["grant_all"].asBoolOrNull() == true,
            allowTest = m["allow_test"].asBoolOrNull() == true,
            keepRunning = m["keep_running"].asBoolOrNull() == true,
            skipVerification = m["skip_verification"].asBoolOrNull() == true,
            bypassLowTargetSdk = m["bypass_low_target_sdk"].asBoolOrNull() == true,
            instant = m["instant"].asBoolOrNull() == true,
            rollback = m["rollback"].asBoolOrNull() == true,
            ignoreDexoptProfile = m["ignore_dexopt_profile"].asBoolOrNull() == true,
            user = InstallUser.parse(m["user"].asStrOrNull()) ?: InstallUser.Current,
            location = InstallLocation.parse(m["location"].asStrOrNull()),
            dexoptFilter = m["dexopt"].asStrOrNull()?.ifBlank { null },
            installerPackage = m["installer_package"].asStrOrNull()?.ifBlank { null },
            referrer = m["referrer"].asStrOrNull()?.ifBlank { null },
        )

    companion object {
        private val pendingLaunch = AtomicReference<Pair<List<String>, List<String>>?>(null)

        fun setPendingLaunch(paths: List<String>, unread: List<String>) {
            pendingLaunch.set(paths to unread)
        }
    }
}
