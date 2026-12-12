package com.modlab.sandbox.engine.binder

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.IBinder

/**
 * Snapshot of an Android 15+ `LaunchActivityItem` intercepted inside `ActivityThread.mH`.
 */
data class LaunchActivityEvent(val intent: Intent?, val activityInfo: ActivityInfo?, val activityToken: IBinder?)

/**
 * Action returned by [ActivityLaunchCallback] to control how `ActivityThread.mH` proceeds.
 */
sealed interface LaunchActivityResolution {
    /** Leave the `LaunchActivityItem` unchanged and let `ActivityThread.mH` process it normally. */
    data object PassThrough : LaunchActivityResolution

    /** Replace the stub `Intent` and/or `ActivityInfo` in-place before `ActivityThread.mH` handles the transaction. */
    data class Rewrite(val targetIntent: Intent? = null, val targetActivityInfo: ActivityInfo? = null) :
        LaunchActivityResolution

    /**
     * Optionally update the `LaunchActivityItem` and re-enqueue the `Message` at the front of `mH`
     * (e.g. while `engine:sandbox` finishes binding the guest `Application`).
     */
    data class DeferAndRequeue(val updatedIntent: Intent? = null, val updatedActivityInfo: ActivityInfo? = null) :
        LaunchActivityResolution
}

/**
 * Extension point mounted by `engine:sandbox` onto [com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerProxy]
 * to translate stub activities back into real guest activities during `EXECUTE_TRANSACTION`.
 */
fun interface ActivityLaunchCallback {
    fun onLaunchActivity(event: LaunchActivityEvent): LaunchActivityResolution

    companion object {
        val PASS_THROUGH: ActivityLaunchCallback = ActivityLaunchCallback { LaunchActivityResolution.PassThrough }
    }
}
