package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.app.Application
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Bundle
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult

/**
 * Aligns Android 14-17+ `ContextImpl.mOpPackageName` and `ContextImpl.mAttributionSource` with the
 * host package/UID while keeping `mBasePackageName` equal to the guest package name.
 *
 * This lets `Context.getPackageName()` remain the guest package while native/framework callers
 * (`AudioTrack` -> `IAudioFlinger`, `AudioManager.requestAudioFocus`, `ClipboardManager`, etc.)
 * present the host's valid UID+package attribution to `system_server` and `audioserver`.
 */
object GuestContextIdentityPatcher {
    @Volatile
    var activeGuestActivity: Pair<String, String>? = null
        internal set

    fun recordActiveGuestActivity(packageName: String, className: String) {
        if (packageName.isNotBlank() && className.isNotBlank()) {
            activeGuestActivity = packageName to className
        }
    }
    fun patchContext(
        context: Context?,
        hostPackageName: String,
        hostUid: Int,
        reflector: HiddenApiReflector = HiddenApiReflector(),
    ): Boolean {
        val impl = unwrapToContextImpl(context) ?: return false
        var patched = false
        val opField = (reflector.findField(impl.javaClass, "mOpPackageName") as? AppResult.Success)?.data
        if (opField != null && reflector.setFieldValue(opField, impl, hostPackageName) is AppResult.Success) {
            patched = true
        }
        val attrField = (reflector.findField(impl.javaClass, "mAttributionSource") as? AppResult.Success)?.data
        if (attrField != null) {
            val current = (reflector.getFieldValue(attrField, impl) as? AppResult.Success)?.data as? AttributionSource
            val rebuilt = buildHostAttributionSource(current, hostPackageName, hostUid)
            if (reflector.setFieldValue(attrField, impl, rebuilt) is AppResult.Success) {
                patched = true
            }
        }
        return patched
    }

    fun installActivityContextPatcher(
        application: Application,
        hostPackageName: String,
        hostUid: Int,
        reflector: HiddenApiReflector = HiddenApiReflector(),
    ) {
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                    patchContext(activity, hostPackageName, hostUid, reflector)
                    recordActiveGuestActivity(activity.packageName, activity.javaClass.name)
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    patchContext(activity, hostPackageName, hostUid, reflector)
                    recordActiveGuestActivity(activity.packageName, activity.javaClass.name)
                }

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityResumed(activity: Activity) {
                    recordActiveGuestActivity(activity.packageName, activity.javaClass.name)
                }

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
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

    private fun buildHostAttributionSource(
        current: AttributionSource?,
        hostPackageName: String,
        hostUid: Int,
    ): AttributionSource {
        val uid = if (hostUid > 0) hostUid else (current?.uid ?: android.os.Process.myUid())
        return AttributionSource.Builder(uid)
            .setPackageName(hostPackageName)
            .setAttributionTag(current?.attributionTag)
            .apply {
                if (current != null) {
                    setPid(current.pid)
                    applyDeviceIdIfSupported(this, current)
                    setNext(current.next)
                }
            }
            .build()
    }

    internal fun applyDeviceIdIfSupported(
        builder: AttributionSource.Builder,
        source: AttributionSource,
        sdkInt: Int = Build.VERSION.SDK_INT,
        onCopyDeviceId: (AttributionSource.Builder, AttributionSource) -> Unit = ::copyDeviceIdOnApi35,
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.VANILLA_ICE_CREAM) return false
        onCopyDeviceId(builder, source)
        return true
    }

    private fun copyDeviceIdOnApi35(builder: AttributionSource.Builder, source: AttributionSource) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            builder.setDeviceId(source.deviceId)
        }
    }

    private const val MAX_UNWRAP_DEPTH = 8
}
