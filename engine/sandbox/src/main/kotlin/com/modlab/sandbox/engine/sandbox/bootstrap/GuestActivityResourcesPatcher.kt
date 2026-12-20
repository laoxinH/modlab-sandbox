package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.util.TypedValue
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult

/**
 * Repairs guest-Activity resource/theme attachment for the Binder LaunchActivityItem path.
 *
 * The guest Activity is instantiated by the system framework in the host process after we rewrite
 * `LaunchActivityItem` to `ActivityInfo(tv.danmaku.bili/...Activity)`. On several OEM frameworks
 * (notably MIUI) the framework still attaches the Activity with the **host** package Resources while
 * `ActivityInfo.theme` is the guest resource id (both live in the 0x7f range). The id then resolves
 * to an unrelated host style, AppCompat/Material cannot see its theme attributes, and inflation
 * fails with `The style on this component requires your app theme to be Theme.AppCompat`.
 *
 * The patcher runs in `Application.ActivityLifecycleCallbacks.onActivityPreCreated`, before guest
 * `Activity.onCreate`, and swaps `Activity.mResources` (plus the underlying `ContextImpl.mResources`)
 * to the guest Application Resources only when the theme id resolves to a non-guest package.
 */
object GuestActivityResourcesPatcher {
    fun installActivityResourcesPatcher(
        application: Application,
        logger: ModLabLogger = NoOpModLabLogger,
        reflector: HiddenApiReflector = HiddenApiReflector(),
    ) {
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                    alignActivityResources(activity, application, logger, reflector)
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

    internal fun alignActivityResources(
        activity: Activity,
        guestApplication: Application,
        logger: ModLabLogger = NoOpModLabLogger,
        reflector: HiddenApiReflector = HiddenApiReflector(),
    ): Boolean {
        val guestResources = runCatching { guestApplication.resources }.getOrNull() ?: return false
        val current = runCatching { activity.resources }.getOrNull()
        val themeId = readThemeResourceId(activity, reflector)
        val guestPackage = runCatching { guestApplication.packageName }.getOrNull().orEmpty()
        val currentThemePackage = resolveThemePackage(current, themeId)
        val guestThemePackage = resolveThemePackage(guestResources, themeId)
        // A token-specific Resources object can legitimately differ from Application.resources.
        // Only repair when the active theme id actually points outside the guest package.
        if (
            currentThemePackage == null ||
            guestThemePackage == null ||
            currentThemePackage == guestThemePackage
        ) {
            return false
        }
        logger.i(
            TAG,
            "Guest activity resources mismatch",
            mapOf(
                "class" to activity.javaClass.name,
                "themeId" to themeId.toString(),
                "currentThemePackage" to currentThemePackage,
                "guestThemePackage" to guestThemePackage,
                "guestPackage" to guestPackage,
            ),
        )
        val patched =
            applyGuestResources(activity, guestResources, reflector, logger, currentThemePackage, guestThemePackage)
        if (patched) {
            logger.i(
                TAG,
                "Rebound guest activity resources",
                mapOf("class" to activity.javaClass.name, "themeId" to themeId.toString()),
            )
        }
        return patched
    }

    private fun applyGuestResources(
        activity: Activity,
        guestResources: android.content.res.Resources,
        reflector: HiddenApiReflector,
        logger: ModLabLogger,
        currentThemePackage: String,
        guestThemePackage: String,
    ): Boolean {
        var patched = false
        if (setResourcesField(activity, guestResources, reflector)) {
            patched = true
        }
        unwrapToContextImpl(activity)?.let { impl ->
            if (setResourcesField(impl, guestResources, reflector)) {
                patched = true
            }
        }
        if (patched) {
            resetCachedTheme(activity, reflector, logger, currentThemePackage, guestThemePackage)
        }
        return patched
    }

    private fun setResourcesField(
        target: Any,
        guestResources: android.content.res.Resources,
        reflector: HiddenApiReflector,
    ): Boolean {
        val field = (reflector.findField(target.javaClass, "mResources") as? AppResult.Success)?.data ?: return false
        return reflector.setFieldValue(field, target, guestResources) is AppResult.Success
    }

    private fun resetCachedTheme(
        activity: Activity,
        reflector: HiddenApiReflector,
        logger: ModLabLogger,
        currentThemePackage: String,
        guestThemePackage: String,
    ) {
        val themeField = (reflector.findField(activity.javaClass, "mTheme") as? AppResult.Success)?.data ?: return
        val current = (reflector.getFieldValue(themeField, activity) as? AppResult.Success)?.data ?: return
        val reset = reflector.setFieldValue(themeField, activity, null) is AppResult.Success
        logger.i(
            TAG,
            "Reset guest activity theme cache",
            mapOf(
                "reset" to reset.toString(),
                "fromPackage" to currentThemePackage,
                "toPackage" to guestThemePackage,
            ),
        )
    }

    internal fun resolveThemePackage(resources: android.content.res.Resources?, themeId: Int): String? {
        if (resources == null || themeId == 0) return null
        return runCatching { resources.getResourcePackageName(themeId) }.getOrNull()
    }

    internal fun readThemeResourceId(activity: Activity, reflector: HiddenApiReflector): Int {
        val field = (reflector.findField(activity.javaClass, "mThemeResource") as? AppResult.Success)?.data
        if (field != null) {
            val value = (reflector.getFieldValue(field, activity) as? AppResult.Success)?.data as? Int
            if (value != null) return value
        }
        return runCatching { activity.applicationInfo.theme }.getOrDefault(0)
    }

    private fun unwrapToContextImpl(context: Context?): Context? {
        var current = context
        var depth = 0
        while (current is ContextWrapper && depth < MAX_UNWRAP_DEPTH) {
            val base = current.baseContext
            if (base == null || base === current) break
            current = base
            depth++
        }
        return current
    }

    private const val TAG = "GuestActivityResources"
    private const val MAX_UNWRAP_DEPTH = 8
}
