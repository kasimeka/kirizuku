package moe.shizuku.manager.ext.cap

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.File
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.toolbox.mergesplits.DeviceProfile
import moe.shizuku.manager.toolbox.mergesplits.MergeMode
import moe.shizuku.manager.toolbox.mergesplits.SplitMerger

/** Capability provider for `mergesplits` (local split APK bundle inspection, merging, and signing). */
class MergeSplitsCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.MERGESPLITS
    override val sliceName: String = "mergesplits"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "inspect_bundle" -> {
                val uriStr = m["uri"].asStrOrNull() ?: return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.Str("missing uri"))
                val uri = uriStr.toUri()
                val cacheFile = File(context.cacheDir, "ext-merge-input.apks")
                val copied = copyUriToFile(uri, cacheFile)
                if (!copied) {
                    return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.Str("could not read archive"))
                }
                val profile = DeviceProfile.current(context)
                val splits = runCatching { SplitMerger.inspectSplits(cacheFile, profile) }.getOrElse { err ->
                    return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.Str(err.message ?: "invalid bundle"))
                }
                val deviceDefaults = SplitMerger.defaultSelection(splits, MergeMode.DeviceOnly)
                val displayName = resolveDisplayName(uri) ?: "bundle.apks"
                LuaValue.map(
                    "ok" to LuaValue.Bool(true),
                    "file_name" to LuaValue.Str(displayName),
                    "suggested_output" to LuaValue.Str(displayName.substringBeforeLast('.') + "-merged.apk"),
                    "device_defaults" to LuaValue.Array(deviceDefaults.map(LuaValue::Str)),
                    "splits" to
                        LuaValue.Array(
                            splits.map { s ->
                                LuaValue.map(
                                    "name" to LuaValue.Str(s.name),
                                    "size_bytes" to LuaValue.of(s.sizeBytes),
                                    "is_base" to LuaValue.Bool(s.isBase),
                                    "matches_device" to LuaValue.Bool(s.matchesDevice),
                                )
                            }
                        ),
                )
            }
            "merge" -> {
                val outputUriStr = m["output_uri"].asStrOrNull()
                    ?: return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.Str("missing output uri"))
                val selected = m["selected_entries"].asArrayOrNull()?.mapNotNull { it.asStrOrNull() }?.toSet().orEmpty()
                val inputFile = File(context.cacheDir, "ext-merge-input.apks")
                if (!inputFile.isFile) {
                    return LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.Str("no bundle loaded"))
                }
                val workDir = File(context.cacheDir, "ext-merge-work")
                val outApk = File(context.cacheDir, "ext-merge-output.apk")
                val result =
                    runCatching {
                        SplitMerger.merge(
                            archive = inputFile,
                            selectedNames = selected,
                            outputApk = outApk,
                            workDir = workDir,
                            onStage = {},
                        )
                        val outUri = outputUriStr.toUri()
                        context.contentResolver.openOutputStream(outUri)?.use { out ->
                            outApk.inputStream().use { inp -> inp.copyTo(out) }
                        } ?: error("could not open output file")
                        outApk.length()
                    }
                outApk.delete()
                result.fold(
                    onSuccess = { size -> LuaValue.map("ok" to LuaValue.Bool(true), "size_bytes" to LuaValue.of(size)) },
                    onFailure = { err ->
                        LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.Str(err.message ?: "merge failed"))
                    },
                )
            }
            else -> throw IllegalArgumentException("unknown mergesplits method: $method")
        }
    }

    private fun copyUriToFile(uri: Uri, dest: File): Boolean =
        runCatching {
            dest.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { inp ->
                dest.outputStream().use { out -> inp.copyTo(out) }
            } != null
        }.getOrDefault(false)

    private fun resolveDisplayName(uri: Uri): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
}
