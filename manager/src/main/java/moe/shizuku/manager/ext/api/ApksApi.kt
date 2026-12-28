package moe.shizuku.manager.ext.api

import android.content.Context
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.install.displayName
import moe.shizuku.manager.toolbox.mergesplits.DeviceProfile
import moe.shizuku.manager.toolbox.mergesplits.MergeMode
import moe.shizuku.manager.toolbox.mergesplits.MergeStage
import moe.shizuku.manager.toolbox.mergesplits.SplitMerger
import moe.shizuku.manager.utils.OwnedJobs

private const val BUNDLES_MAX = 4
private const val SPLITS_MAX = 512

/** Merging holds a whole app in memory. */
private const val MERGES_MAX = 1

private class MergeCancelled : Exception()

private class Merge(
    private val app: Context,
    private val bundle: File,
    private val entries: Set<String>,
    private val target: String,
) {
    sealed interface State {
        data class Running(val stage: MergeStage) : State

        data class Done(val sizeBytes: Long) : State

        data class Failed(val message: String) : State

        data object Cancelled : State
    }

    @Volatile private var cancelled = false

    private val changes = Changes()

    @Volatile
    var state: State = State.Running(MergeStage.Extracting)
        private set(value) {
            field = value
            changes.mark()
        }

    val followed = Followed.Changing(changes) { state !is State.Running }

    /** Taken note of between two stages. */
    fun cancel() {
        cancelled = true
    }

    @Suppress("TooGenericExceptionCaught") // The merger reads an untrusted archive, which can fail any way.
    fun run() {
        val output = File(bundle.path + ".merged")
        state =
            try {
                SplitMerger.merge(bundle, entries, output, File(bundle.path + ".work"), ::enter)
                stopIfCancelled()
                val sink =
                    app.contentResolver.openOutputStream(target.toUri())
                        ?: throw IOException("the target cannot be written")
                sink.use { output.inputStream().use { merged -> merged.copyTo(it) } }
                State.Done(output.length())
            } catch (_: MergeCancelled) {
                State.Cancelled
            } catch (e: Exception) {
                State.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                output.delete()
            }
    }

    private fun enter(stage: MergeStage) {
        stopIfCancelled()
        state = State.Running(stage)
    }

    private fun stopIfCancelled() {
        if (cancelled) throw MergeCancelled()
    }
}

/** Copies of the bundles that extensions opened, the newest [BUNDLES_MAX] of them, each known only to its opener. */
private class OpenBundles(private val folder: File) {
    private class Bundle(val owner: String, val file: File)

    private val bundles = LinkedHashMap<String, Bundle>()

    init {
        folder.deleteRecursively()
    }

    fun newFile(): Pair<String, File> {
        val token = UUID.randomUUID().toString()
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no room for the bundle")
        return token to File(folder, "$token.apks")
    }

    @Synchronized
    fun keep(owner: String, token: String, file: File) {
        bundles[token] = Bundle(owner, file)
        while (bundles.size > BUNDLES_MAX) bundles.remove(bundles.keys.first())?.file?.delete()
    }

    @Synchronized fun find(owner: String, token: String): File? = bundles[token]?.takeIf { it.owner == owner }?.file
}

internal fun apksApi(app: Context): ApiNamespace {
    val bundles by lazy { OpenBundles(File(app.cacheDir, "ext-apks")) }
    val merges = OwnedJobs<Merge>(MERGES_MAX) { it.state !is Merge.State.Running }
    return apiNamespace("apks") {
        on("open") {
            val uri = pickedUri("uri").toUri()
            val (token, file) = bundles.newFile()
            val splits =
                try {
                    val source =
                        app.contentResolver.openInputStream(uri) ?: throw IOException("the bundle cannot be read")
                    source.use { input -> file.outputStream().use { input.copyTo(it) } }
                    SplitMerger.inspectSplits(file, DeviceProfile.current(app))
                } catch (e: IOException) {
                    file.delete()
                    refuse(ApiErrorCode.UNSUPPORTED, e.message ?: "this is not a bundle of APKs")
                }
            if (splits.isEmpty() || splits.size > SPLITS_MAX) {
                file.delete()
                refuse(ApiErrorCode.UNSUPPORTED, "a bundle holds 1 to $SPLITS_MAX APKs, this one ${splits.size}")
            }
            bundles.keep(owner, token, file)
            val fileName = displayName(app, uri) ?: "bundle.apks"
            record(
                "bundle" to token.lua(),
                "file_name" to fileName.lua(),
                "suggested_output" to (fileName.substringBeforeLast('.') + "-merged.apk").lua(),
                "device_defaults" to SplitMerger.defaultSelection(splits, MergeMode.DeviceOnly).lua { it.lua() },
                "splits" to
                    splits.lua { split ->
                        record(
                            "name" to split.name.lua(),
                            "size" to split.sizeBytes.lua(),
                            "base" to split.isBase.lua(),
                            "matches_device" to split.matchesDevice.lua(),
                        )
                    },
            )
        }
        on("merge") {
            val target = pickedUri("target_uri")
            val entries = args.texts("entries", SPLITS_MAX).toSet()
            val file =
                bundles.find(owner, args.text("bundle")) ?: refuse(ApiErrorCode.NOT_FOUND, "no such bundle is open")
            val merge = Merge(app, file, entries, target)
            val id = merges.add(owner, merge) ?: refuse(ApiErrorCode.BUSY, "another merge is running")
            thread(name = "kiri-merge-$id", isDaemon = true) { merge.run() }
            record("job" to id.lua())
        }
        onFollowed("job", { merges.find(owner, args.jobId())?.followed }) {
            val merge = merges.find(owner, args.jobId()) ?: refuse(ApiErrorCode.NOT_FOUND, "no such job")
            when (val state = merge.state) {
                is Merge.State.Running ->
                    record("state" to "running".lua(), "stage" to state.stage.name.lowercase().lua())
                is Merge.State.Done -> record("state" to "done".lua(), "size" to state.sizeBytes.lua())
                is Merge.State.Failed -> record("state" to "failed".lua(), "message" to state.message.lua())
                Merge.State.Cancelled -> record("state" to "cancelled".lua())
            }
        }
        on("cancel") {
            val merge = merges.find(owner, args.jobId()) ?: refuse(ApiErrorCode.NOT_FOUND, "no such job")
            merge.cancel()
            LuaValue.Nil
        }
    }
}
