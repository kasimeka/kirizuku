package rikka.shizuku.server

import android.os.Binder
import kirizuku.log.BinderTrigger
import kirizuku.log.Handover
import kirizuku.log.Recipient
import org.junit.Assert.assertEquals
import org.junit.Test

class BinderHandoverPolicyTest {

    @Test
    fun `app started never force-stops the manager regardless of handover outcome`() {
        Handover.entries.forEach { outcome ->
            assertEquals(
                ManagerHandoverAction.DONE,
                decideManagerRetry(BinderTrigger.APP_STARTED, outcome, managerAlreadyAttached = false),
            )
            assertEquals(
                ManagerHandoverAction.DONE,
                decideManagerRetry(BinderTrigger.APP_STARTED, outcome, managerAlreadyAttached = true),
            )
        }
    }

    @Test
    fun `start retries with force-stop only when handover did not succeed and manager is not attached`() {
        assertEquals(
            ManagerHandoverAction.FORCE_STOP_AND_RETRY,
            decideManagerRetry(BinderTrigger.START, Handover.FAILED, managerAlreadyAttached = false),
        )
        assertEquals(
            ManagerHandoverAction.FORCE_STOP_AND_RETRY,
            decideManagerRetry(BinderTrigger.START, Handover.NO_PROVIDER, managerAlreadyAttached = false),
        )
        assertEquals(
            ManagerHandoverAction.DONE,
            decideManagerRetry(BinderTrigger.START, Handover.TAKEN, managerAlreadyAttached = false),
        )
        assertEquals(
            ManagerHandoverAction.DONE,
            decideManagerRetry(BinderTrigger.START, Handover.FAILED, managerAlreadyAttached = true),
        )
    }

    @Test
    fun `a server on its way out hands its binder to nobody`() {
        val handover = BinderHandover(Binder(), "manager", servesUser = { true }, verifyManager = { true })
        handover.leave()
        assertEquals(
            Handover.NOT_TAKEN,
            handover.toApp("app", userId = 0, Recipient.APP, BinderTrigger.APP_STARTED, attempt = 1),
        )
    }

    private class CountedProviders(private val there: Boolean = true) : ExternalProviders<String> {
        /** Taken and not given back, by user. */
        val held = mutableMapOf<Int, Int>()

        override fun take(name: String, userId: Int): String? {
            if (!there) return null
            held.merge(userId, 1, Int::plus)
            return name
        }

        override fun release(name: String, userId: Int) {
            held.merge(userId, -1, Int::plus)
        }
    }

    @Test
    fun `a provider is given back in the user it was taken in, whatever the hand-over makes of it`() {
        val providers = CountedProviders()
        assertEquals("app.shizuku", providers.lend("app.shizuku", 10, onReleaseFailed = { throw it }) { it })
        assertEquals(mapOf(10 to 0), providers.held)

        val failed = runCatching {
            providers.lend("app.shizuku", 10, onReleaseFailed = { throw it }) { error("the app's provider threw") }
        }
        assertEquals("the app's provider threw", failed.exceptionOrNull()?.message)
        assertEquals(mapOf(10 to 0), providers.held)
    }

    @Test
    fun `a provider that is not there is not given back`() {
        val providers = CountedProviders(there = false)
        assertEquals(null, providers.lend("app.shizuku", 10, onReleaseFailed = { throw it }) { it })
        assertEquals(emptyMap<Int, Int>(), providers.held)
    }

    @Test
    fun `unlocked trigger never force-stops the manager`() {
        assertEquals(
            ManagerHandoverAction.DONE,
            decideManagerRetry(BinderTrigger.UNLOCKED, Handover.FAILED, managerAlreadyAttached = false),
        )
    }
}
