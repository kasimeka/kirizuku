package moe.shizuku.manager.ext.cap

import android.content.Context
import android.os.Environment
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.toolbox.files.FileOpRunner
import moe.shizuku.manager.toolbox.files.FilePreview
import moe.shizuku.manager.toolbox.files.fileKindIconName
import moe.shizuku.manager.toolbox.files.formatFileDetail
import moe.shizuku.manager.toolbox.files.kindOf
import moe.shizuku.manager.toolbox.files.loadPreview
import moe.shizuku.manager.toolbox.files.openFileWith
import moe.shizuku.manager.toolbox.install.isInstallerPackage

/** Capability provider for `files` browsing, previewing, and cancellable privileged file operations. */
class FilesCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.FILES
    override val sliceName: String = "files"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in setOf("is_available", "accepts_install", "op_status", "cancel_op")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "is_available" -> LuaValue.map("available" to LuaValue.Bool(PrivilegedFiles.isAvailable()))
            "list" -> {
                val path = m["path"].asStrOrNull() ?: Environment.getExternalStorageDirectory().path
                val result = runCatching { PrivilegedFiles.list(path) }
                result.fold(
                    onSuccess = { entries ->
                        LuaValue.map(
                            "ok" to LuaValue.Bool(true),
                            "entries" to
                                LuaValue.Array(
                                    entries.map { entry ->
                                        val kind = kindOf(entry.name, entry.directory)
                                        LuaValue.map(
                                            "name" to LuaValue.of(entry.name),
                                            "directory" to LuaValue.Bool(entry.directory),
                                            "size" to LuaValue.of(entry.size),
                                            "modified" to LuaValue.of(entry.modified),
                                            "kind" to LuaValue.of(kind.name.lowercase()),
                                            "icon" to LuaValue.of(fileKindIconName(kind)),
                                            "detail" to LuaValue.of(formatFileDetail(entry)),
                                        )
                                    }
                                ),
                        )
                    },
                    onFailure = { err ->
                        LuaValue.map(
                            "ok" to LuaValue.Bool(false),
                            "error" to LuaValue.of(err.message ?: err.javaClass.simpleName),
                        )
                    },
                )
            }
            "preview" -> {
                val path = m["path"].asStrOrNull() ?: return LuaValue.map("status" to LuaValue.of("unreadable"))
                when (val preview = loadPreview(path)) {
                    is FilePreview.Shown ->
                        LuaValue.map(
                            "status" to LuaValue.of("shown"),
                            "text" to LuaValue.of(preview.text),
                            "truncated" to LuaValue.Bool(preview.truncated),
                        )
                    FilePreview.Binary -> LuaValue.map("status" to LuaValue.of("binary"))
                    FilePreview.Unreadable -> LuaValue.map("status" to LuaValue.of("unreadable"))
                }
            }
            "open_with" -> {
                val path = m["path"].asStrOrNull().orEmpty()
                val name = m["name"].asStrOrNull().orEmpty()
                LuaValue.map("opened" to LuaValue.Bool(openFileWith(context, path, name)))
            }
            "accepts_install" -> {
                val name = m["name"].asStrOrNull().orEmpty()
                val installEnabled =
                    ExtensionId.parse("install")?.let { ExtensionHost.store(context).isEnabled(it) } == true
                LuaValue.Bool(installEnabled && isInstallerPackage(name))
            }
            "open_installer" -> {
                val paths = m["paths"].asArrayOrNull().orEmpty().mapNotNull { it.asStrOrNull() }
                InstallerCapability.setPendingLaunch(paths, emptyList())
                LuaValue.Bool(true)
            }
            "mkdir" -> {
                val path = m["path"].asStrOrNull().orEmpty()
                runCatching { PrivilegedFiles.mkdir(path); true }
                    .fold(
                        onSuccess = { LuaValue.map("ok" to LuaValue.Bool(it)) },
                        onFailure = { LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of(it.message.orEmpty())) },
                    )
            }
            "rename" -> {
                val from = m["from"].asStrOrNull().orEmpty()
                val to = m["to"].asStrOrNull().orEmpty()
                runCatching { PrivilegedFiles.rename(from, to) }
                    .fold(
                        onSuccess = { LuaValue.map("ok" to LuaValue.Bool(it)) },
                        onFailure = { LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of(it.message.orEmpty())) },
                    )
            }
            "start_op" -> {
                val kind = m["kind"].asStrOrNull().orEmpty()
                val paths = m["paths"].asArrayOrNull().orEmpty().mapNotNull { it.asStrOrNull() }
                val target = m["target"].asStrOrNull().orEmpty()
                LuaValue.map("op_id" to LuaValue.of(FileOpRunner.start(kind, paths, target)))
            }
            "op_status" -> {
                val opId = m["op_id"].asIntOrNull() ?: return LuaValue.map("running" to LuaValue.Bool(false))
                val status = FileOpRunner.status(opId) ?: return LuaValue.map("running" to LuaValue.Bool(false))
                LuaValue.map(
                    "running" to LuaValue.Bool(status.running),
                    "stage" to LuaValue.of(status.stage),
                    "name" to LuaValue.of(status.name),
                    "done" to LuaValue.of(status.done),
                    "total" to LuaValue.of(status.total),
                    "fraction" to (status.fraction?.let { LuaValue.of(it.toDouble()) } ?: LuaValue.Nil),
                    "outcome" to (status.outcome?.let(LuaValue::Str) ?: LuaValue.Nil),
                    "error" to (status.error?.let(LuaValue::Str) ?: LuaValue.Nil),
                )
            }
            "cancel_op" -> {
                val opId = m["op_id"].asIntOrNull() ?: return LuaValue.Bool(false)
                LuaValue.Bool(FileOpRunner.cancel(opId))
            }
            else -> throw IllegalArgumentException("unknown files method: $method")
        }
    }
}
