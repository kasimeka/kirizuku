package moe.shizuku.manager.ext.auth

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import moe.shizuku.manager.authorization.Confirmation
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.ext.manifest.ExtensionId

/** What came of asking the user to confirm something for an extension. */
internal sealed interface Asked {
    data class Answered(val confirmation: Confirmation) : Asked

    /** The extension's screen is not open, so there is nowhere to ask. */
    data object NotShown : Asked

    data object Busy : Asked
}

private class Question(val reason: String) {
    val answer = CompletableDeferred<Confirmation>()
}

/** The user's fingerprint or screen lock, for an extension's own actions. The extension only hears what came of it. */
internal object Confirmations {
    private val shown: MutableSet<ExtensionId> = ConcurrentHashMap.newKeySet()
    private val open = MutableStateFlow<Map<ExtensionId, Question>>(emptyMap())

    /** A question that is open stays: some phones put a screen of their own in front to take the PIN. */
    fun setShown(id: ExtensionId, isShown: Boolean) {
        val _ = if (isShown) shown.add(id) else shown.remove(id)
    }

    suspend fun ask(id: ExtensionId, reason: String): Asked {
        if (id !in shown) return Asked.NotShown
        val question = Question(reason)
        open.update { if (id in it) it else it + (id to question) }
        if (open.value[id] !== question) return Asked.Busy
        return try {
            Asked.Answered(question.answer.await())
        } finally {
            open.update { it - id }
        }
    }

    fun cancel(id: ExtensionId) {
        open.value[id]?.answer?.complete(Confirmation.REFUSED)
    }

    @Composable
    fun Prompt(id: ExtensionId, extensionName: String) {
        val questions by open.collectAsState()
        val question = questions[id] ?: return
        val activity = LocalActivity.current as? ComponentActivity
        LaunchedEffect(question) {
            var answer = Confirmation.REFUSED
            try {
                if (activity != null) answer = GrantAuthenticator.confirm(activity, extensionName, question.reason)
            } finally {
                question.answer.complete(answer)
            }
        }
    }
}
