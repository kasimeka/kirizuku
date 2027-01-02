package moe.shizuku.manager.lockdown

import android.app.Activity
import android.app.Application
import android.os.Bundle

/** While the phone is locked down, every screen of this app is the one that asks for the owner. */
internal object LockdownGate : Application.ActivityLifecycleCallbacks {
    override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = guard(activity)

    /** One that was open as the lockdown began. */
    override fun onActivityPreStarted(activity: Activity) = guard(activity)

    private fun guard(activity: Activity) {
        if (activity is UnlockActivity || activity.isFinishing || !Lockdowns.isOn()) return
        activity.startActivity(UnlockActivity.intent(activity))
        activity.finish()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
