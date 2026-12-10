package moe.shizuku.stub

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kirizuku.log.StubForward

/**
 * Passes automation on to the hidden copy, under the copy's own name.
 *
 * The start, stop and watchdog actions are what an automation app sends this package, and they are built from whichever
 * name the app had when the automation was written. While hidden, the copy answers to its own package name and compares
 * what it receives against it, so a request passed on as it stands is one the copy reads and then ignores
 * - silently, which is the worst way for an automation to stop working. Only the name is translated on the way through.
 *
 * The status request is the one that asks a question rather than giving an order: it is an ordered broadcast whose
 * result is the answer, so it is passed on as one and the answer handed back. Sent unordered, the copy's answer would
 * go nowhere and the caller would read a null result as "off".
 */
class StubAutomationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        StubForwarding.forward(context, AUTOMATION, action) { target ->
            val translated =
                StubForwarding.translatedAction(action, context.packageName, target)
                    ?: return@forward StubForward.NotOwnAction(action, target)

            val forwarded =
                StubForwarding.forwarded(intent, target).setAction(translated).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)

            if (action?.endsWith(".$STATUS_SUFFIX") == true) {
                askStatus(context, forwarded, action, target)
            } else {
                context.sendBroadcast(forwarded)
                StubForward.Forwarded(AUTOMATION, action, target)
            }
        }
    }

    /**
     * The status question, forwarded as a question.
     *
     * The answer comes back to the receiver below instead of to this method, which is why the broadcast is held open
     * while it is asked: the caller is waiting on a result, and there is nothing to hand it until the copy has
     * answered. The result is set on the receiver the caller is waiting on - not on the one that carried the answer -
     * and then that receiver is finished.
     */
    private fun askStatus(context: Context, forwarded: Intent, action: String, target: String): StubForward {
        val pending = goAsync()
        return try {
            context.sendOrderedBroadcast(
                forwarded,
                null,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        // The result of an ordered broadcast is read off the receiver that was handed it, not out of
                        // its intent: code and data together, so whatever the copy answered arrives at the caller
                        // unchanged.
                        pending.resultCode = resultCode
                        pending.resultData = resultData
                        pending.finish()
                    }
                },
                null,
                Activity.RESULT_OK,
                null,
                null,
            )
            StubForward.Forwarded(STATUS, action, target)
        } catch (
            // Whatever the ordered broadcast throws, the caller is let go, and the stub says why.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            pending.finish()
            StubForward.Failed(STATUS, action, target, tr)
        }
    }

    private companion object {
        /**
         * The one action here whose result carries an answer. Its spelling is the manager's, in WatchdogStatusReceiver;
         * a stub cannot share code with the app it was cut out of, so the suffix is repeated rather than referenced.
         */
        const val STATUS_SUFFIX = "WATCHDOG_STATUS"
    }
}
