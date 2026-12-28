package moe.shizuku.manager.ext.ui

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tells the extension of text typed into the search field of an id once the typing pauses, so that a word is one search
 * and not one per letter. Whatever the user does next is told after it: call [flush] first.
 */
internal class TypedText(private val scope: CoroutineScope, private val tell: (id: String, text: String) -> Unit) {
    private class Waiting(val id: String, val job: Job, val send: () -> Unit)

    private var waiting: Waiting? = null

    fun type(id: String, text: String, onSend: (String) -> Unit) {
        if (waiting?.id == id) forget() else flush()
        val send = {
            onSend(text)
            tell(id, text)
        }
        if (text.isEmpty()) {
            send()
            return
        }
        val job = scope.launch {
            delay(TYPING_PAUSE)
            flush()
        }
        waiting = Waiting(id, job, send)
    }

    fun flush() {
        val send = waiting?.send ?: return
        forget()
        send()
    }

    private fun forget() {
        waiting?.job?.cancel()
        waiting = null
    }

    private companion object {
        val TYPING_PAUSE = 250.milliseconds
    }
}
