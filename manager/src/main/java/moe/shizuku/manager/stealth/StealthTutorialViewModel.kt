package moe.shizuku.manager.stealth

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.annotation.PluralsRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.AppWhat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.utils.ORIGINAL_PACKAGE_NAME
import moe.shizuku.manager.utils.buildApkFilename
import moe.shizuku.manager.utils.changePackageName
import moe.shizuku.manager.utils.createStubApk
import moe.shizuku.manager.utils.installPackage
import moe.shizuku.manager.utils.wakeStub

sealed class UiState {
    data class Idle(val action: Action) : UiState()

    object Loading : UiState()

    data class Error(val error: Exception) : UiState()
}

enum class Action {
    HIDE,
    UNHIDE,
    REHIDE,
}

class StealthTutorialViewModel(application: Application, private val saved: SavedStateHandle) :
    AndroidViewModel(application) {
    private val app: Application = getApplication()
    private val appContext = app.applicationContext

    private val _uiState = MutableLiveData<UiState>(UiState.Idle(HIDE))
    val uiState: LiveData<UiState> = _uiState

    /** The copy is saved, and the app under the old name is to go. Kept when the process goes, as the names are. */
    val asksToUninstall: StateFlow<Boolean> = saved.getStateFlow(ASKS_TO_UNINSTALL, false)

    fun settleUninstall() {
        saved[ASKS_TO_UNINSTALL] = false
    }

    private fun isShizukuHidden() =
        runCatching {
                appContext.packageManager.getPackageInfo(ORIGINAL_PACKAGE_NAME, 0)
            }
            .isFailure

    init {
        refresh()
    }

    fun refresh() {
        val action =
            if (isShizukuHidden()) Action.UNHIDE
            else if (app.packageName == ORIGINAL_PACKAGE_NAME) Action.HIDE else Action.REHIDE
        _uiState.value = UiState.Idle(action)
    }

    /** Null for a name made up here; [displayName] null for the one the app already has. */
    fun setNames(packageName: String?, displayName: String?) {
        saved[PACKAGE_NAME] = packageName ?: app.packageName.appendRandomSuffix()
        saved[DISPLAY_NAME] = displayName
    }

    /** Builds the copy and saves it to [folder]. */
    fun hide(folder: Uri) = change {
        val packageName = checkNotNull(saved.get<String>(PACKAGE_NAME)) { "The new package name got lost" }
        val apk =
            File(app.applicationInfo.sourceDir)
                .changePackageName(packageName, maybeCreateSigningKey = true, displayName = saved[DISPLAY_NAME])
        failing = STEALTH_SAVE_FAILED
        try {
            exportApk(appContext, folder, apk)
        } finally {
            val _ = apk.delete()
        }
        withContext(Dispatchers.Main) { saved[ASKS_TO_UNINSTALL] = true }
    }

    /** The stub holds the name clients still ask for and passes what it receives to this app, the installed copy. */
    fun unhide() = change {
        val stub = createStubApk(ORIGINAL_PACKAGE_NAME, app.packageName)
        val refusal = CompletableDeferred<String?>()
        appContext.installPackage(stub) { isInstalled, message ->
            // Here, as the page may be gone by the time Android's own dialog is answered. A stub that never ran counts
            // as stopped and gets no broadcasts.
            if (isInstalled) wakeStub(appContext, ORIGINAL_PACKAGE_NAME)
            val _ = refusal.complete(if (isInstalled) null else message ?: "Install failed")
        }
        refusal.await()?.let { throw IOException(it) }
    }

    /** What a change that fails now is recorded as. */
    private class Step(var failing: AppWhat = STEALTH_PREPARE_FAILED)

    // The repackaging libraries throw whatever their parsers meet; every failure is shown and logged alike.
    @Suppress("TooGenericExceptionCaught")
    private fun change(step: suspend Step.() -> Unit) {
        _uiState.value = Loading
        val at = Step()
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { at.step() }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = UiState.Error(e)
                // The dialog can show the sentence; the log keeps the exception's class.
                Log.event(AppEvent(at.failing, ErrorClass.of(e)))
            }
        }
    }

    private companion object {
        const val PACKAGE_NAME = "package_name"
        const val DISPLAY_NAME = "display_name"
        const val ASKS_TO_UNINSTALL = "asks_to_uninstall"
    }
}

/**
 * The longest a launcher name can be and still be one: past this most launchers cut it off with an ellipsis, which
 * leaves a name that cannot tell the copy from the app it is a copy of.
 */
const val MAX_DISPLAY_NAME_LENGTH = 30

/** The problem with [this] as a launcher name, or null when there is none. Blank keeps the copy's current name. */
@PluralsRes
fun String.validateDisplayName(): Int? =
    if (trim().length > MAX_DISPLAY_NAME_LENGTH) R.plurals.stealth_error_display_name_too_long else null

fun String.validatePackageName(): Int? =
    when {
        this.isBlank() -> null

        !this.matches(Regex("^[a-zA-Z0-9.]+$")) -> R.string.stealth_error_invalid_characters

        this.split('.').any { it.firstOrNull()?.isDigit() == true } -> R.string.stealth_error_segment_starts_with_number

        this.split('.').size < 2 -> R.string.stealth_error_needs_two_segments

        this.endsWith('.') -> R.string.stealth_error_ends_with_period

        else -> null
    }

internal fun String.appendRandomSuffix(): String {
    val letters = ('a'..'z')
    val chars = letters + ('0'..'9')

    val first = letters.random()
    val rest = (1..4).map { chars.random() }

    val randomSuffix = (listOf(first) + rest).joinToString("")

    return "$this.$randomSuffix"
}

internal fun exportApk(context: Context, outDir: Uri, apk: File) {
    val cr = context.contentResolver

    // Only a tree the platform can name by id can be written; checking here makes the failure a sentence.
    val treeDocumentId =
        try {
            DocumentsContract.getTreeDocumentId(outDir)
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("That folder cannot be written to. Pick one on internal storage.", e)
        }
    val docUri = DocumentsContract.buildDocumentUriUsingTree(outDir, treeDocumentId)
    val doc = createApkDocument(cr, docUri) ?: error("Could not create a file in the selected folder")

    val output = checkNotNull(cr.openOutputStream(doc)) { "The new file could not be opened for writing" }
    output.use { out -> apk.inputStream().use { input -> input.copyTo(out) } }
}

// The folder's provider runs in another process, and whatever it throws arrives here.
@Suppress("TooGenericExceptionCaught")
private fun createApkDocument(cr: ContentResolver, docUri: Uri): Uri? =
    try {
        DocumentsContract.createDocument(cr, docUri, "application/vnd.android.package-archive", buildApkFilename())
    } catch (e: Exception) {
        throw IllegalStateException("The folder refused a new file: ${e.message}", e)
    }
