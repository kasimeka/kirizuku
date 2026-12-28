package moe.shizuku.manager.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.storage.Destination
import moe.shizuku.manager.storage.ReadOutcome
import moe.shizuku.manager.storage.Receipt
import moe.shizuku.manager.storage.Refusal
import moe.shizuku.manager.ui.theme.ShizukuTheme

/** What became of a backup that another app handed over. */
sealed interface RestoreAnswer {
    data class Restored(val receipt: Receipt) : RestoreAnswer

    data class Refused(val why: Refusal) : RestoreAnswer
}

/** Restores the backup of an app with the same signature, private items too, and answers what became of it. */
class RestoreActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val from = callingPackage?.takeIf(::hasSameSigner)
        val backup = intent.data
        if (from == null || backup == null) {
            finish()
            return
        }
        enableEdgeToEdge()
        setContent {
            // Leaving would not stop it, and the app that asked would never hear that it is done.
            BackHandler {}
            ShizukuTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    ) {
                        LoadingIndicator()
                        Text(stringResource(R.string.handover_receiving), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        lifecycleScope.launch {
            val answer = withContext(Dispatchers.IO + NonCancellable) { restore(backup, from) }
            setResult(Activity.RESULT_OK, answer.toIntent())
            finish()
        }
    }

    private fun restore(uri: Uri, from: String): RestoreAnswer =
        when (val read = open(uri)) {
            is ReadOutcome.Refused -> RestoreAnswer.Refused(read.why)
            is ReadOutcome.Ok ->
                RestoreAnswer.Restored(AppBackup.restore(this, read.backup)).also {
                    ShizukuSettings.setHandedOverBy(from)
                }
        }

    private fun open(uri: Uri): ReadOutcome =
        try {
            contentResolver.openInputStream(uri)?.use { AppBackup.read(this, it, Destination.SAME_SIGNER) }
                ?: ReadOutcome.Refused(NOT_A_BACKUP)
        } catch (_: IOException) {
            ReadOutcome.Refused(DAMAGED)
        } catch (_: SecurityException) {
            ReadOutcome.Refused(DAMAGED)
        }

    companion object {
        private const val EXTRA_RESTORED = "restored"
        private const val EXTRA_FAILED = "failed"
        private const val EXTRA_REFUSED = "refused"

        internal fun RestoreAnswer.toIntent(): Intent =
            when (this) {
                is RestoreAnswer.Restored ->
                    Intent()
                        .putExtra(EXTRA_RESTORED, receipt.restored.toTypedArray())
                        .putExtra(EXTRA_FAILED, receipt.failed.toTypedArray())
                is RestoreAnswer.Refused -> Intent().putExtra(EXTRA_REFUSED, why.name)
            }

        /** Null when it did not answer. */
        fun answerIn(result: Intent?): RestoreAnswer? {
            val restored = result?.getStringArrayExtra(EXTRA_RESTORED)
            val refusal = Refusal.entries.firstOrNull { it.name == result?.getStringExtra(EXTRA_REFUSED) }
            return when {
                restored != null -> {
                    val failed = result.getStringArrayExtra(EXTRA_FAILED).orEmpty()
                    RestoreAnswer.Restored(Receipt(restored.toSet(), failed.toSet()))
                }
                refusal != null -> RestoreAnswer.Refused(refusal)
                else -> null
            }
        }
    }
}
