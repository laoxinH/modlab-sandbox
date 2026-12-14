package com.modlab.sandbox.engine.sandbox.diagnostics

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.util.Collections
import java.util.WeakHashMap

/**
 * Attaches to a guest [Application] after bootstrap to cover the full post-splash lifecycle:
 * - Tracks recent guest Activity breadcrumbs (`onCreate` / `onResume` / `onDestroy`)
 * - Re-wraps `Thread.defaultUncaughtExceptionHandler` if third-party crash SDKs (Bugly, Crashlytics,
 *   Umeng, etc.) replace it after `Application.onCreate` or after the splash screen
 */
internal object GuestLifecycleCrashMonitor {
    private val attachedApps = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<Application, Boolean>()),
    )

    fun attach(application: Application, metadata: GuestCrashMetadata, recorder: GuestCrashAndLaunchLogRecorder) {
        if (!attachedApps.add(application)) return
        recorder.ensureOutermostUncaughtExceptionHandler(metadata)
        runCatching {
            application.registerActivityLifecycleCallbacks(
                object : Application.ActivityLifecycleCallbacks {
                    private var firstResumeLogged = false

                    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                        recorder.recordBreadcrumb(activity.javaClass.name, "CREATED")
                    }

                    override fun onActivityStarted(activity: Activity) = Unit

                    override fun onActivityResumed(activity: Activity) {
                        val name = activity.javaClass.name
                        recorder.recordBreadcrumb(name, "RESUMED")
                        recorder.ensureOutermostUncaughtExceptionHandler(metadata)
                        if (!firstResumeLogged) {
                            firstResumeLogged = true
                            recorder.recordLaunchEvent(
                                packageName = metadata.packageName,
                                userId = metadata.userId,
                                slotIndex = metadata.slotIndex,
                                event = "FIRST_ACTIVITY_RESUMED",
                                detail = "activity=$name",
                            )
                        }
                    }

                    override fun onActivityPaused(activity: Activity) = Unit

                    override fun onActivityStopped(activity: Activity) = Unit

                    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                    override fun onActivityDestroyed(activity: Activity) {
                        recorder.recordBreadcrumb(activity.javaClass.name, "DESTROYED")
                    }
                },
            )
        }
    }
}
