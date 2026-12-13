package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.app.Application
import android.content.pm.ActivityInfo
import android.os.Bundle
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord

/**
 * Generic screen-orientation routing & runtime synchronization for virtualized guest Activities.
 *
 * 1. Manifest-level frame-0 routing picks `StubLandscapeActivity$PN` for non-translucent landscape
 *    guest activities so Unity/Unreal/SurfaceView games never flash portrait or recreate surfaces.
 * 2. Runtime pre-create sync applies the exact Manifest `ActivityInfo.screenOrientation` before
 *    guest `onCreate()` body executes, without interfering with later guest `setRequestedOrientation`.
 */
object GuestActivityOrientationPatcher {
    private val LANDSCAPE_ORIENTATIONS: Set<Int> = setOf(
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
    )

    fun isLandscapeOrientation(screenOrientation: Int): Boolean = screenOrientation in LANDSCAPE_ORIENTATIONS

    fun installOrientationSync(
        application: Application,
        packageRecord: VirtualPackageRecord,
        reflector: HiddenApiReflector = HiddenApiReflector(),
    ) {
        val orientationMap = buildOrientationMap(packageRecord)
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                    syncActivityOrientation(
                        activity = activity,
                        declaredOrientations = orientationMap,
                        reflector = reflector,
                    )
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    internal fun buildOrientationMap(packageRecord: VirtualPackageRecord): Map<String, Int> = packageRecord.components
        .asSequence()
        .filter { it.kind == VirtualComponentKind.ACTIVITY }
        .filter { it.screenOrientation != VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED }
        .associate { it.className to it.screenOrientation }

    internal fun syncActivityOrientation(
        activity: Activity,
        declaredOrientations: Map<String, Int>,
        reflector: HiddenApiReflector = HiddenApiReflector(),
    ): Boolean {
        val targetOrientation = resolveTargetOrientation(activity, declaredOrientations, reflector)
        return applyOrientationSafely(
            targetOrientation = targetOrientation,
            currentOrientationProvider = { activity.requestedOrientation },
            orientationSetter = { orientation -> activity.requestedOrientation = orientation },
        )
    }

    @Suppress("SwallowedException")
    internal fun applyOrientationSafely(
        targetOrientation: Int,
        currentOrientationProvider: () -> Int,
        orientationSetter: (Int) -> Unit,
    ): Boolean {
        if (targetOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
            return false
        }
        val current = runCatching(currentOrientationProvider)
            .getOrDefault(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        if (current == targetOrientation) {
            return false
        }
        return try {
            orientationSetter(targetOrientation)
            true
        } catch (_: IllegalStateException) {
            // Android API 26-37 throws IllegalStateException when fixing orientation on translucent Activities.
            false
        }
    }

    private fun resolveTargetOrientation(
        activity: Activity,
        declaredOrientations: Map<String, Int>,
        reflector: HiddenApiReflector,
    ): Int {
        declaredOrientations[activity.javaClass.name]?.let { return it }
        val field = (reflector.findField(Activity::class.java, "mActivityInfo") as? AppResult.Success)?.data
            ?: return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val info = (reflector.getFieldValue(field, activity) as? AppResult.Success)?.data as? ActivityInfo
        return info?.screenOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}
