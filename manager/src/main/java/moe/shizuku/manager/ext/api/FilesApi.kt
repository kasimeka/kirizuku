package moe.shizuku.manager.ext.api

import android.os.Environment
import java.io.IOException
import java.io.InputStream
import moe.shizuku.manager.ext.app.OPENED_MAX
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.stored.copyAll
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.files.ArchiveCodec
import moe.shizuku.manager.files.ConflictPlan
import moe.shizuku.manager.files.DirectoryPages
import moe.shizuku.manager.files.DirectoryView
import moe.shizuku.manager.files.FileJobRunner
import moe.shizuku.manager.files.FileQuery
import moe.shizuku.manager.files.FileSearches
import moe.shizuku.manager.files.FileStore
import moe.shizuku.manager.files.FileThumbnail
import moe.shizuku.manager.files.FilesBackend
import moe.shizuku.manager.files.FoundFile
import moe.shizuku.manager.files.FsPath
import moe.shizuku.manager.files.ModeBits
import moe.shizuku.manager.files.PrivatePaths
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.manage.SystemPartitions
import moe.shizuku.manager.toolbox.files.FileKind
import moe.shizuku.manager.toolbox.files.editableText
import moe.shizuku.manager.toolbox.files.fileKindIconName
import moe.shizuku.manager.toolbox.files.formatFileDetail
import moe.shizuku.manager.toolbox.files.kindOf
import moe.shizuku.manager.toolbox.files.mimeOf
import moe.shizuku.manager.toolbox.install.InstallInbox
import moe.shizuku.manager.toolbox.install.isInstallerPackage
import moe.shizuku.manager.users.AppUser
import moe.shizuku.manager.users.UserState
import moe.shizuku.manager.users.Users
import rikka.shizuku.Shizuku
import rikka.shizuku.server.UserKind

private const val NAMES_MAX = 16_384
private const val PREVIEW_BYTES_MAX = 64 * 1024
private const val INSTALL_PATHS_MAX = 256
/** The text crosses into the extension's VM, capped at 8 MiB, several times over; a longer file is previewed. */
private const val READ_TEXT_BYTES_MAX = 256 * 1024
private const val WRITE_TEXT_BYTES_MAX = 2 * 1024 * 1024
private const val MODE_MAX = 0xFFF
private const val FILE_NAME_LENGTH_MAX = 255
private const val SHARE_PATHS_MAX = 256
private val HEX = HexFormat { upperCase = false }

/** What the rest of the app does with a file. */
internal interface FileHandover {
    fun access(): FilesBackend.Mode

    /** False when no app takes it. */
    fun openWith(path: String, name: String, mimeType: String?, chooser: Boolean): Boolean

    /** Lets the user pick an app for them. */
    fun share(paths: List<String>)

    /** What another app handed over. */
    @Throws(IOException::class) fun open(uri: String): InputStream

    fun hasInstaller(): Boolean
}

internal fun filesApi(
    files: FileStore,
    jobs: FileJobRunner,
    searches: FileSearches,
    handover: FileHandover,
): ApiNamespace =
    apiNamespace("files") {
        on("status") { record("access" to handover.access().wire.lua()) }
        on("storages") { storages(hasProfiles = Capability.FILES_PROFILES in ownManifest().capabilities) }
        system()
        folders(files)
        search(searches)
        contents(files)
        otherApps(files, handover)
        changes(files)
        fileJobs(files, jobs, handover)
    }

private fun reading(reach: Reach = Reach.LOOK): ApiNeeds = {
    needsOf(Capability.FILES_READ, listOf(args.path("path").value to reach))
}

private fun readingEach(): ApiNeeds = {
    needsOf(Capability.FILES_READ, args.paths("paths").map { it.value to Reach.LOOK })
}

private fun changing(vararg names: String): ApiNeeds = {
    needsOf(Capability.FILES_WRITE, names.map { args.path(it).value to Reach.CHANGE })
}

private fun ApiCall.jobPaths(): List<Pair<String, Reach>> {
    val op = args.choice("op", FileJobRunner.Op.entries) { it.wire }
    val target = if (op == FileJobRunner.Op.DELETE) null else args.path("target").value to Reach.CHANGE
    val sources =
        when (op) {
            FileJobRunner.Op.COPY,
            FileJobRunner.Op.ARCHIVE -> args.paths("paths").map { it.value to Reach.READ_ALL }
            FileJobRunner.Op.MOVE,
            FileJobRunner.Op.DELETE -> args.paths("paths").map { it.value to Reach.CHANGE }
            FileJobRunner.Op.EXTRACT -> listOf(args.path("path").value to Reach.LOOK)
            FileJobRunner.Op.SAVE -> emptyList()
        }
    return sources + listOfNotNull(target)
}

private fun ApiNamespaceBuilder.system() {
    on("system") {
        val isRoot = isServerRoot()
        record("writable" to (isRoot && SystemPartitions.isWritable()).lua(), "root" to isRoot.lua())
    }
    onChecked("set_system_writable", { requireRoot() }) {
        val writable = args.flag("writable")
        when (val change = SystemPartitions.setWritable(writable)) {
            SystemPartitions.Change.Done -> LuaValue.Nil
            is SystemPartitions.Change.Impossible -> refuse(ApiErrorCode.UNSUPPORTED, change.reason)
            SystemPartitions.Change.Refused -> refuse(ApiErrorCode.FAILED, "Android did not allow it")
        }
    }
}

private fun ApiNamespaceBuilder.folders(files: FileStore) {
    val pages = DirectoryPages(serverNow = { Shizuku.binder }) { path -> files.listRich(path) }
    onNeeding("list", reading()) {
        val path = args.path("path").value
        val page = pages.read(path, args, LIST_ROWS_MAX, refresh = args.flagOrNull("refresh") == true)
        record(
            "items" to page.entries.lua { entryRecord(it, path) },
            "offset" to page.offset.lua(),
            "total" to page.total.lua(),
            "truncated" to page.truncated.lua(),
        )
    }
    onNeeding("names", reading()) {
        val page = pages.read(args.path("path").value, args, NAMES_MAX, refresh = false)
        record(
            "items" to page.entries.lua { it.name.display.lua() },
            "offset" to page.offset.lua(),
            "total" to page.total.lua(),
        )
    }
    onNeeding("stat", reading()) {
        val path = args.path("path")
        entryRecord(files.existing(path.value), path.parent)
    }
}

private fun ApiNamespaceBuilder.search(searches: FileSearches) {
    onNeeding("search", reading(Reach.SEARCH)) {
        val text = args.text("query").trim()
        if (text.isEmpty()) refuse(ApiErrorCode.INVALID, "'query' is empty")
        val query = FileQuery(args.path("path").value, text, showHidden = args.flagOrNull("show_hidden") == true)
        record("search" to searches.start(owner, query).lua())
    }
    onFollowed("found", { searches.followed(owner, args.searchId()) }) {
        val request = args.page(LIST_ROWS_MAX)
        searches.read(owner, args.searchId()) { it.lua(request) { file -> foundRecord(file) } } ?: noSuchSearch()
    }
    onFollowed("found_paths", { searches.followed(owner, args.searchId()) }) {
        val request = args.page(NAMES_MAX)
        searches.read(owner, args.searchId()) { snapshot ->
            snapshot.lua(request) { FsPath.join(it.folder, it.entry.name.display).lua() }
        } ?: noSuchSearch()
    }
    on("stop_search") {
        if (!searches.stop(owner, args.searchId())) noSuchSearch()
        LuaValue.Nil
    }
}

private fun ApiArgs.searchId(): Int = int("search", 1..Int.MAX_VALUE)

private fun noSuchSearch(): Nothing = refuse(ApiErrorCode.NOT_FOUND, "no such search, or a later one took its place")

private fun FileSearches.Snapshot.lua(request: PageRequest, encode: (FoundFile) -> LuaValue): LuaValue {
    val page = found.pageOf(request, encode).asMapOrNull().orEmpty()
    val ending =
        when (val how = state) {
            FileSearches.State.Running -> mapOf("state" to "running".lua())
            is FileSearches.State.Done -> mapOf("state" to "done".lua(), "truncated" to how.truncated.lua())
            is FileSearches.State.Failed -> mapOf("state" to "failed".lua(), "message" to how.message.lua())
        }
    return record((page + ending).toList())
}

private fun ApiNamespaceBuilder.contents(files: FileStore) {
    onNeeding("preview", reading()) {
        val bytes = files.head(args.path("path").value, PREVIEW_BYTES_MAX)
        if (0.toByte() in bytes && args.flagOrNull("as_text") != true) {
            record("kind" to "binary".lua())
        } else {
            record(
                "kind" to "text".lua(),
                "text" to bytes.toString(Charsets.UTF_8).replace('\u0000', '\uFFFD').lua(),
                "truncated" to (bytes.size == PREVIEW_BYTES_MAX).lua(),
            )
        }
    }
    onNeeding("read_text", reading()) {
        val path = args.path("path")
        val bytes = files.head(path.value, READ_TEXT_BYTES_MAX + 1)
        if (bytes.size > READ_TEXT_BYTES_MAX) {
            refuse(ApiErrorCode.TOO_LARGE, "${path.name} is over ${READ_TEXT_BYTES_MAX / BYTES_PER_KIB} KiB")
        }
        // Shown as text it is not, a file would be saved as that text too.
        editableText(bytes)?.lua() ?: refuse(ApiErrorCode.UNSUPPORTED, "${path.name} is not a text file")
    }
    onNeeding("open", reading()) { record("stream" to handOver(files.read(args.path("path").value)).lua()) }
    onNeeding("archive_entries", reading()) {
        val path = args.path("path")
        val format = files.archiveFormat(path)
        val list = { files.read(path.value).use { ArchiveCodec.list(it, format) } }
        val page =
            paged("files.archive_entries $path", LIST_ROWS_MAX, list) { entry ->
                record(
                    "path" to entry.path.lua(),
                    "directory" to entry.directory.lua(),
                    "size" to entry.size.lua(),
                    "modified" to entry.modifiedMs.lua(),
                )
            }
        record((page.asMapOrNull().orEmpty() + ("format" to format.wire.lua())).toList())
    }
}

private fun ApiNamespaceBuilder.otherApps(files: FileStore, handover: FileHandover) {
    onNeeding("open_with", reading()) {
        val path = args.path("path")
        val _ = files.existing(path.value)
        val opened =
            handover.openWith(
                path = path.value,
                name = args.textOrNull("name") ?: path.name,
                mimeType = args.mimeTypeOrNull("mime_type"),
                chooser = args.flagOrNull("chooser") == true,
            )
        if (opened) LuaValue.Nil else refuse(ApiErrorCode.UNSUPPORTED, "no app opens ${path.name}")
    }
    onNeeding("share", readingEach()) {
        val paths = args.paths("paths", SHARE_PATHS_MAX)
        paths.forEach {
            if (files.existing(it.value).opensAsDirectory) refuse(ApiErrorCode.UNSUPPORTED, "${it.name} is a folder")
        }
        handover.share(paths.map { it.value })
        LuaValue.Nil
    }
    on("can_install") { (handover.hasInstaller() && isInstallerPackage(args.text("name"))).lua() }
    onNeeding("install", readingEach()) {
        val paths = args.paths("paths", INSTALL_PATHS_MAX)
        if (!handover.hasInstaller()) refuse(ApiErrorCode.UNSUPPORTED, "the installer is switched off")
        paths
            .firstOrNull { !isInstallerPackage(it.name) }
            ?.let { refuse(ApiErrorCode.INVALID, "${it.name} is not a package") }
        paths.forEach { PrivatePaths.requireOutside(it.value) }
        InstallInbox.put(paths.map { it.value }, emptyList())
        LuaValue.Nil
    }
}

private fun ApiNamespaceBuilder.changes(files: FileStore) {
    onNeeding("mkdir", changing("path")) {
        val path = files.free(args.path("path"))
        files.mkdir(path)
        LuaValue.Nil
    }
    onNeeding("create_file", changing("path")) {
        val path = files.free(args.path("path"))
        files.createFile(path)
        LuaValue.Nil
    }
    onNeeding("rename", changing("from", "to")) {
        val from = args.path("from")
        val to = args.path("to")
        val _ = files.existing(from.value)
        // The system call replaces what has the new name. Only the case may differ, on storage that ignores it.
        if (!from.value.equals(to.value, ignoreCase = true)) files.free(to)
        changed(files.rename(from.value, to.value), "could not rename ${from.name}")
    }
    onNeeding("chmod", changing("path")) {
        val path = args.path("path").value
        val mode = args.int("mode", 0..MODE_MAX)
        val _ = files.existing(path)
        files.chmod(path, mode)
        LuaValue.Nil
    }
    onNeeding("chown", changing("path")) {
        val path = args.path("path").value
        val uid = args.int("uid", 0..Int.MAX_VALUE)
        val gid = args.int("gid", 0..Int.MAX_VALUE)
        val _ = files.existing(path)
        files.chown(path, uid, gid)
        LuaValue.Nil
    }
    onNeeding("write_text", changing("path")) {
        val path = args.path("path")
        val bytes = args.text("text", WRITE_TEXT_BYTES_MAX).toByteArray()
        if (bytes.size > WRITE_TEXT_BYTES_MAX) {
            refuse(ApiErrorCode.TOO_LARGE, "a text of over ${WRITE_TEXT_BYTES_MAX / BYTES_PER_KIB} KiB")
        }
        files.write(path.value).use { it.write(bytes) }
        LuaValue.Nil
    }
    onNeeding("write", changing("path")) {
        val path = args.path("path")
        val isAdded = args.flagOrNull("append") == true
        val written = source().use { bytes -> files.write(path.value, isAdded).use { copyAll(bytes, it) } }
        record("size_bytes" to written.lua())
    }
}

private fun ApiNamespaceBuilder.fileJobs(files: FileStore, jobs: FileJobRunner, handover: FileHandover) {
    onNeeding("start", { needsOf(Capability.FILES_WRITE, jobPaths()) }) {
        val id =
            jobs.start(owner, jobRequest(files, handover))
                ?: refuse(ApiErrorCode.BUSY, "${FileJobRunner.JOBS_MAX} file jobs run already")
        record("job" to id.lua())
    }
    onFollowed("job", { jobs.followed(owner, args.jobId()) }) {
        when (val state = jobs.status(owner, args.jobId())) {
            is FileJobRunner.JobState.Known -> state.lua()
            FileJobRunner.JobState.Unknown -> refuse(ApiErrorCode.NOT_FOUND, "no such job")
        }
    }
    on("resolve") {
        val decision =
            ConflictPlan.Decision(
                action = args.choice("action", ConflictPlan.Action.entries) { it.wire },
                scope =
                    args.choiceOrNull("scope", ConflictPlan.Scope.entries) { it.wire } ?: ConflictPlan.Scope.THIS_ITEM,
            )
        if (!jobs.resolveConflict(owner, args.jobId(), decision)) {
            refuse(ApiErrorCode.NOT_FOUND, "no such job waits for an answer")
        }
        LuaValue.Nil
    }
    on("cancel") {
        if (!jobs.cancel(owner, args.jobId())) refuse(ApiErrorCode.NOT_FOUND, "no such job is running")
        LuaValue.Nil
    }
}

internal fun ApiArgs.jobId(): Int = int("job", 1..Int.MAX_VALUE)

private fun storages(hasProfiles: Boolean): LuaValue {
    // Null in a test on the JVM.
    @Suppress("SdCardPath") val internal = Environment.getExternalStorageDirectory()?.path ?: "/sdcard"
    val own =
        listOf(
            Triple(internal, "Internal storage", "internal"),
            Triple("$internal/Android/data", "Android/data", "app_data"),
            Triple("$internal/Android/obb", "Android/obb", "app_obb"),
            Triple("/data/local/tmp", "Temp (/data/local/tmp)", "tmp"),
            Triple("/system", "System", "system"),
            Triple("/", "Root (/)", "root"),
        )
    val profiles =
        if (hasProfiles) Users.all().filter { it.kind == UserKind.WORK_PROFILE && !it.id.isSelf() } else emptyList()
    return LuaValue.Array(
        own.map { (path, label, kind) ->
            record("path" to path.lua(), "label" to label.lua(), "kind" to kind.lua())
        } + profiles.map(::storageOf)
    )
}

private fun storageOf(profile: AppUser): LuaValue =
    record(
        "path" to "/storage/emulated/${profile.id.value}".lua(),
        "label" to profile.name?.lua(),
        "kind" to "profile".lua(),
        "user_id" to profile.id.value.lua(),
        "paused" to (profile.state != UserState.RUNNING).lua(),
    )

private enum class Order {
    ASCENDING,
    DESCENDING,
}

private fun DirectoryPages.read(path: String, args: ApiArgs, rowsMax: Int, refresh: Boolean) =
    args.page(rowsMax).let { request ->
        page(
            path = path,
            view =
                DirectoryView(
                    sort = args.choiceOrNull("sort", DirectoryView.Sort.entries) { it.wire } ?: DirectoryView.Sort.NAME,
                    descending = args.choiceOrNull("order", Order.entries) { it.name.lowercase() } == Order.DESCENDING,
                    showHidden = args.flagOrNull("show_hidden") == true,
                ),
            offset = request.offset,
            limit = request.limit,
            refresh = refresh,
        )
    }

private fun FileStore.existing(path: String): PrivilegedFiles.RichEntry =
    statRich(path) ?: refuse(ApiErrorCode.NOT_FOUND, "$path is not there, or may not be read")

private fun FileStore.free(path: AbsolutePath): String =
    if (exists(path.value)) refuse(ApiErrorCode.EXISTS, "${path.name} already exists") else path.value

/** Up to [bytesMax] bytes from the start of a file. InputStream.readNBytes is only in Android 13 and later. */
@Throws(IOException::class)
private fun FileStore.head(path: String, bytesMax: Int): ByteArray {
    val _ = existing(path)
    return read(path).use { it.readUpTo(bytesMax) }
}

private fun InputStream.readUpTo(bytesMax: Int): ByteArray {
    val buffer = ByteArray(bytesMax)
    var filled = 0
    while (filled < bytesMax) {
        val read = read(buffer, filled, bytesMax - filled)
        if (read < 0) break
        filled += read
    }
    return buffer.copyOf(filled)
}

/** The name only decides between kinds of archive that look the same inside. */
private fun FileStore.archiveFormat(path: AbsolutePath): ArchiveCodec.Format {
    val named = ArchiveCodec.Format.fromName(path.name)
    return when (val found = ArchiveCodec.Format.fromContent(head(path.value, ArchiveCodec.HEAD_BYTES))) {
        null -> refuse(ApiErrorCode.UNSUPPORTED, "${path.name} is not an archive this app reads")
        ArchiveCodec.Format.ZIP ->
            named.takeIf { it == ArchiveCodec.Format.APKS || it == ArchiveCodec.Format.XAPK } ?: found
        else -> found
    }
}

private val MIME_TYPE = Regex("""(\*/\*|[a-z]+/(\*|[a-z0-9][a-z0-9.+_-]*))""")

private fun ApiArgs.mimeTypeOrNull(name: String): String? =
    textOrNull(name)?.also {
        if (!MIME_TYPE.matches(it)) refuse(ApiErrorCode.INVALID, "'$name' is a type like text/plain or image/*")
    }

private fun entryRecord(entry: PrivilegedFiles.RichEntry, folder: String): LuaValue = record(entryFields(entry, folder))

private fun foundRecord(file: FoundFile): LuaValue =
    record(entryFields(file.entry, file.folder) + ("folder" to file.folder.lua()))

private fun entryFields(entry: PrivilegedFiles.RichEntry, folder: String): List<Pair<String, LuaValue?>> {
    val name = entry.name.display
    val directory = entry.opensAsDirectory
    val kind = kindOf(name, directory)
    return listOf(
        "name" to name.lua(),
        "raw_hex" to entry.name.raw.toHexString(HEX).lua(),
        "ext" to FsPath.extensionOf(name).lua(),
        "directory" to directory.lua(),
        "entry_kind" to entry.kind.wire.lua(),
        "mode" to entry.mode.lua(),
        "mode_octal" to ModeBits.toOctalString(entry.mode).lua(),
        "mode_symbolic" to ModeBits.toSymbolic(entry.mode).lua(),
        "uid" to entry.uid.lua(),
        "gid" to entry.gid.lua(),
        "size" to entry.size.lua(),
        "modified" to entry.modified.lua(),
        "symlink_target" to entry.symlinkTarget?.display?.lua(),
        "selinux" to entry.selinuxContext?.lua(),
        "is_archive" to (!directory && FsPath.isArchiveName(name)).lua(),
        "mime" to mimeOf(name).lua(),
        "kind" to kind.name.lowercase().lua(),
        "icon" to fileKindIconName(kind).lua(),
        "thumbnail" to thumbnailOf(entry, kind, folder)?.encode()?.lua(),
        "detail" to formatFileDetail(PrivilegedFiles.Entry(name, directory, entry.size, entry.modified)).lua(),
    )
}

internal fun thumbnailOf(entry: PrivilegedFiles.RichEntry, kind: FileKind, folder: String): FileThumbnail? {
    val source =
        when (kind) {
            FileKind.IMAGE -> FileThumbnail.Source.IMAGE
            FileKind.VIDEO -> FileThumbnail.Source.VIDEO
            FileKind.AUDIO -> FileThumbnail.Source.COVER
            FileKind.PACKAGE -> FileThumbnail.Source.APP
            FileKind.FOLDER,
            FileKind.ARCHIVE,
            FileKind.DOCUMENT,
            FileKind.CODE,
            FileKind.FONT,
            FileKind.OTHER -> return null
        }
    return FileThumbnail(source, entry.modified, entry.size, FsPath.join(folder, entry.name.display))
}

private fun ApiCall.jobRequest(files: FileStore, handover: FileHandover): FileJobRunner.Request {
    fun sources() = args.paths("paths").map { it.value }
    fun target() = args.path("target")
    return when (args.choice("op", FileJobRunner.Op.entries) { it.wire }) {
        FileJobRunner.Op.COPY -> FileJobRunner.Request.Copy(sources(), target().value)
        FileJobRunner.Op.MOVE -> FileJobRunner.Request.Move(sources(), target().value)
        FileJobRunner.Op.DELETE -> FileJobRunner.Request.Delete(sources())
        FileJobRunner.Op.ARCHIVE ->
            FileJobRunner.Request.Archive(
                sources(),
                files.free(target()),
                args.choice(
                    "format",
                    listOf(ArchiveCodec.Format.ZIP, ArchiveCodec.Format.TAR, ArchiveCodec.Format.TAR_GZ),
                ) {
                    it.wire
                },
            )
        FileJobRunner.Op.EXTRACT -> {
            val archive = args.path("path")
            FileJobRunner.Request.Extract(archive.value, target().value, files.archiveFormat(archive))
        }
        FileJobRunner.Op.SAVE -> {
            val incoming =
                args.records("files", OPENED_MAX).map { file ->
                    val uri = file.text("uri")
                    if (uri !in context.pickedUris) refuse(ApiErrorCode.DENIED, "'files' has one the user did not open")
                    FileJobRunner.Incoming(file.fileName("name")) { handover.open(uri) }
                }
            if (incoming.isEmpty()) refuse(ApiErrorCode.INVALID, "'files' is empty")
            FileJobRunner.Request.Save(incoming, target().value)
        }
    }
}

private fun ApiArgs.fileName(name: String): String =
    text(name, FILE_NAME_LENGTH_MAX).takeIf { it.isNotBlank() && it != "." && it != ".." && '/' !in it }
        ?: refuse(ApiErrorCode.INVALID, "'$name' is not a file name")

private fun FileJobRunner.JobState.Known.lua(): LuaValue {
    fun state(name: String, vararg fields: Pair<String, LuaValue>) =
        record("state" to name.lua(), "op" to op.wire.lua(), *fields)
    return when (this) {
        is FileJobRunner.JobState.Running ->
            state(
                "running",
                "done_count" to doneCount.lua(),
                "total_count" to totalCount.lua(),
                "bytes_done" to bytesDone.lua(),
                "current_name" to currentName.lua(),
            )
        is FileJobRunner.JobState.Conflict ->
            state(
                "conflict",
                "source" to source.lua(),
                "target" to dest.lua(),
                "kind" to kind.wire.lua(),
                "can_merge" to kind.canMerge.lua(),
            )
        is FileJobRunner.JobState.Done ->
            state("done", "changed_count" to changedCount.lua(), "skipped_count" to skippedCount.lua())
        is FileJobRunner.JobState.Cancelled ->
            state("cancelled", "changed_count" to changedCount.lua(), "skipped_count" to skippedCount.lua())
        is FileJobRunner.JobState.Failed -> state("failed", "message" to message.lua())
    }
}
