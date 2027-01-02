package moe.shizuku.manager.lockdown

import android.app.Activity
import android.app.Application
import android.os.Bundle
import moe.shizuku.manager.manage.HidingLaunchActivity

/** While the phone is locked down, every screen of this app is the one that asks for the owner. */
internal object LockdownGate : Application.ActivityLifecycleCallbacks {
    private var started = 0
    private var isOwnerIn = false

    /**
     * For an owner who was confirmed while Shizuku could not start, which only they can see to, in this app. It lasts
     * until they leave the app. On the main thread, as the callbacks are.
     */
    fun letOwnerIn() {
        isOwnerIn = true
    }

    override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = guard(activity)

    /** One that was open as the lockdown began. */
    override fun onActivityPreStarted(activity: Activity) = guard(activity)

    private fun guard(activity: Activity) {
        val isGuarded = Lockdowns.isOn() && !isOwnerIn
        // The second shows nothing, and opens the one app that is left where that has to be done from here.
        val isPassage = activity is UnlockActivity || activity is HidingLaunchActivity
        if (!isGuarded || isPassage || activity.isFinishing) return
        activity.startActivity(UnlockActivity.intent(activity))
        activity.finish()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) {
        started++
    }

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) {
        started--
        if (started == 0 && !activity.isChangingConfigurations) isOwnerIn = false
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
