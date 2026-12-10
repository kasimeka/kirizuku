package moe.shizuku.stub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kirizuku.log.StubForward

/**
 * Passes a binder request aimed at the name this stub holds on to the hidden copy.
 *
 * This is the request rish and old clients make, and the reason the stub is installed at all: an export made before
 * hiding, or anything else that names the package the app used to have, keeps working once this is in place.
 */
class StubBinderRequestReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // Recorded because this is the half of the flow that cannot be seen from either end: whether the request left
        // the stub, and which package it was pointed at.
        StubForwarding.forward(context, BINDER_BROADCAST, intent.action) { target ->
            // FLAG_RECEIVER_FOREGROUND shares its bit with FLAG_ACTIVITY_CLEAR_TOP, which a broadcast does not read:
            // here it asks for the copy to be woken now rather than queued behind whatever else is on its way.
            context.sendBroadcast(StubForwarding.forwarded(intent, target).addFlags(Intent.FLAG_RECEIVER_FOREGROUND))
            StubForward.Forwarded(BINDER_BROADCAST, intent.action, target)
        }
    }
}
