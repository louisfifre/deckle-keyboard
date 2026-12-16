package local.apps.dictation

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Bundle

/** The app's process: opens the event log before anything else runs, and follows the screens and the memory. */
class DictationApp : Application() {

    override fun onCreate() {
        super.onCreate()
        EventLog.start(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = tell(activity, "created")
            override fun onActivityStarted(activity: Activity) = tell(activity, "started")
            override fun onActivityResumed(activity: Activity) = tell(activity, "resumed")
            override fun onActivityPaused(activity: Activity) = tell(activity, "paused")
            override fun onActivityStopped(activity: Activity) = tell(activity, "stopped")
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) = tell(activity, "destroyed")
        })
    }

    private fun tell(activity: Activity, what: String) = EventLog.info("activity", "${activity.javaClass.simpleName} $what")

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        EventLog.info("app", "trim memory: ${EventLog.constant(ComponentCallbacks2::class.java, "TRIM_MEMORY_", level)}")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        EventLog.warn("app", "low memory")
    }
}
