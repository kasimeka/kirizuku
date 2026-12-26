package moe.shizuku.manager.ext.cap

import android.content.Context
import android.os.Environment
import java.io.FileInputStream
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.files.ArchiveCodec
import moe.shizuku.manager.files.FilesBackend
import moe.shizuku.manager.files.FsPath
import moe.shizuku.manager.files.ModeBits
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.toolbox.files.FilePreview
import moe.shizuku.manager.toolbox.files.fileKindIconName
import moe.shizuku.manager.toolbox.files.formatFileDetail
import moe.shizuku.manager.toolbox.files.kindOf
import moe.shizuku.manager.toolbox.files.loadPreview
import moe.shizuku.manager.toolbox.files.openFileWith
import moe.shizuku.manager.toolbox.install.isInstallerPackage

/** Read-only `files.read` capability backed by `PrivilegedFiles` syscalls. */
class FilesReadCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.FILES_READ
    override val sliceName: String = "files_read"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in setOf("is_available", "accepts_install", "storages")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "is_available" ->
                LuaValue.map(
                    "available" to LuaValue.Bool(true),
                    "privileged" to LuaValue.Bool(PrivilegedFiles.isAvailable()),
                    "mode" to LuaValue.of(FilesBackend.mode().wire),
                )
            "storages" -> listStorages()
            "list" -> listDir(m)
            "stat" -> statPath(m)
            "preview" -> previewPath(m)
            "read_text" -> readTextFile(m)
            "archive_list" -> listArchive(m)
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
            else -> throw IllegalArgumentException("unknown files_read method: $method")
        }
    }

    private fun listStorages(): LuaValue {
        val internal = Environment.getExternalStorageDirectory().path
        val items =
            listOf(
                Triple(internal, "Internal storage", "internal"),
                Triple("$internal/Android/data", "Android/data", "app_data"),
                Triple("$internal/Android/obb", "Android/obb", "app_obb"),
                Triple("/data/local/tmp", "Temp (/data/local/tmp)", "tmp"),
                Triple("/system", "System", "system"),
                Triple("/", "Root (/)", "root"),
            )
        return LuaValue.map(
            "storages" to
                LuaValue.Array(
                    items.map { (path, label, kind) ->
                        LuaValue.map(
                            "path" to LuaValue.of(path),
                            "label" to LuaValue.of(label),
                            "kind" to LuaValue.of(kind),
                        )
                    }
                )
        )
    }

    private fun listDir(m: Map<String, LuaValue>): LuaValue {
        val path = m["path"].asStrOrNull() ?: Environment.getExternalStorageDirectory().path
        val limit = (m["limit"].asIntOrNull() ?: PrivilegedFiles.DIR_ENTRIES_MAX).coerceIn(1, PrivilegedFiles.DIR_ENTRIES_MAX)
        val result = runCatching { FilesBackend.listRich(path, limit) }
        return result.fold(
            onSuccess = { listing ->
                LuaValue.map(
                    "ok" to LuaValue.Bool(true),
                    "truncated" to LuaValue.Bool(listing.truncated),
                    "entries" to LuaValue.Array(listing.entries.map(::entryToLua)),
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

    private fun statPath(m: Map<String, LuaValue>): LuaValue {
        val path = m["path"].asStrOrNull() ?: return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of("missing path"))
        val result = runCatching { FilesBackend.statRich(path) }
        return result.fold(
            onSuccess = { entry ->
                if (entry == null) {
                    LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of("not found"))
                } else {
                    LuaValue.map("ok" to LuaValue.Bool(true), "entry" to entryToLua(entry))
                }
            },
            onFailure = { err ->
                LuaValue.map(
                    "ok" to LuaValue.Bool(false),
                    "error" to LuaValue.of(err.message ?: err.javaClass.simpleName),
                )
            },
        )
    }

    private fun readTextFile(m: Map<String, LuaValue>): LuaValue {
        val path = m["path"].asStrOrNull() ?: return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of("missing path"))
        return runCatching {
            val st = FilesBackend.statRich(path)
            if (st != null && st.size > TEXT_EDITOR_BYTES_MAX) {
                return LuaValue.map("ok" to LuaValue.Bool(false), "too_large" to LuaValue.Bool(true), "size" to LuaValue.of(st.size))
            }
            FilesBackend.openRead(path).use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { input ->
                    val bytes = input.readNBytes(TEXT_EDITOR_BYTES_MAX + 1)
                    if (bytes.size > TEXT_EDITOR_BYTES_MAX) {
                        LuaValue.map("ok" to LuaValue.Bool(false), "too_large" to LuaValue.Bool(true))
                    } else {
                        LuaValue.map("ok" to LuaValue.Bool(true), "text" to LuaValue.of(String(bytes, Charsets.UTF_8)))
                    }
                }
            }
        }.getOrElse { err ->
            LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of(err.message ?: err.javaClass.simpleName))
        }
    }

    private fun listArchive(m: Map<String, LuaValue>): LuaValue {
        val path = m["path"].asStrOrNull() ?: return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of("missing path"))
        val format =
            ArchiveCodec.Format.fromName(path)
                ?: return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of("unsupported archive"))
        return runCatching {
            FilesBackend.openRead(path).use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { input ->
                    val entries = ArchiveCodec.list(input, format)
                    LuaValue.map(
                        "ok" to LuaValue.Bool(true),
                        "format" to LuaValue.of(format.wire),
                        "entries" to
                            LuaValue.Array(
                                entries.map { e ->
                                    LuaValue.map(
                                        "path" to LuaValue.of(e.path),
                                        "directory" to LuaValue.Bool(e.directory),
                                        "size" to LuaValue.of(e.size),
                                        "modified" to LuaValue.of(e.modifiedMs),
                                    )
                                }
                            ),
                    )
                }
            }
        }.getOrElse { err ->
            LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of(err.message ?: err.javaClass.simpleName))
        }
    }

    private fun previewPath(m: Map<String, LuaValue>): LuaValue {
        val path = m["path"].asStrOrNull() ?: return LuaValue.map("status" to LuaValue.of("unreadable"))
        return when (val preview = loadPreview(path)) {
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

    private fun entryToLua(entry: PrivilegedFiles.RichEntry): LuaValue {
        val isDir = entry.kind == ModeBits.EntryKind.DIRECTORY
        val uiKind = kindOf(entry.name.display, isDir)
        val compatEntry = PrivilegedFiles.Entry(entry.name.display, isDir, entry.size, entry.modified)
        val targetMap =
            entry.symlinkTarget?.let {
                LuaValue.map(
                    "raw_hex" to LuaValue.of(toHex(it.raw)),
                    "display" to LuaValue.of(it.display),
                )
            } ?: LuaValue.Nil
        return LuaValue.map(
            "name" to LuaValue.of(entry.name.display),
            "raw_hex" to LuaValue.of(toHex(entry.name.raw)),
            "ext" to LuaValue.of(FsPath.extensionOf(entry.name.display)),
            "directory" to LuaValue.Bool(isDir),
            "entry_kind" to LuaValue.of(entry.kind.wire),
            "mode" to LuaValue.of(entry.mode),
            "mode_octal" to LuaValue.of(ModeBits.toOctalString(entry.mode)),
            "mode_symbolic" to LuaValue.of(ModeBits.toSymbolic(entry.mode)),
            "uid" to LuaValue.of(entry.uid),
            "gid" to LuaValue.of(entry.gid),
            "size" to LuaValue.of(entry.size),
            "modified" to LuaValue.of(entry.modified),
            "symlink_target" to targetMap,
            "selinux" to (entry.selinuxContext?.let(LuaValue::Str) ?: LuaValue.Nil),
            "is_archive" to LuaValue.Bool(FsPath.isArchiveName(entry.name.display)),
            "kind" to LuaValue.of(uiKind.name.lowercase()),
            "icon" to LuaValue.of(fileKindIconName(uiKind)),
            "detail" to LuaValue.of(formatFileDetail(compatEntry)),
        )
    }

    private companion object {
        const val HEX_CHARS = "0123456789abcdef"
        const val TEXT_EDITOR_BYTES_MAX = 2 * 1024 * 1024

        fun toHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(out)
        }
    }
}
