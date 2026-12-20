package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderProxyRegistry
import com.modlab.sandbox.engine.binder.loopback.BinderLoopbackDispatcher
import com.modlab.sandbox.engine.binder.loopback.BinderLoopbackInstaller
import com.modlab.sandbox.engine.binder.loopback.BinderLoopbackMode
import com.modlab.sandbox.engine.binder.loopback.BinderLoopbackPlan
import com.modlab.sandbox.engine.binder.loopback.NativePassthroughGuard
import com.modlab.sandbox.engine.nativeio.BinderTransactHookBridge
import com.modlab.sandbox.engine.xposed.XposedInternalBypass
import java.io.File

/**
 * Coordinates `engine:native-io`'s `RegisterNatives(BinderProxy.transactNative)` hook with
 * `engine:binder`'s local `IXxx$Stub` loopback dispatcher inside `engine:sandbox`.
 *
 * Respects module isolation (`engine:binder` and `engine:native-io` remain peer-isolated).
 * If the native hook fails to install, gracefully falls back to classic Java `ServiceManager`
 * proxies with structured diagnostic logging.
 */
internal object BinderLoopbackBootstrapper {
    private const val TAG = "BinderLoopback"
    private const val PROP_LOOPBACK_MODE = "debug.modlab.binder_loopback"

    private val nativePassthroughGuard: NativePassthroughGuard = object : NativePassthroughGuard {
        override fun <T> runPassthrough(block: () -> T): T = XposedInternalBypass.runBypassed {
            BinderTransactHookBridge.runPassthrough(block)
        }
    }

    fun resolveMode(stealthPolicy: StealthPolicy, propertyOverride: String? = null): BinderLoopbackMode =
        when ((propertyOverride ?: readSystemProperty(PROP_LOOPBACK_MODE)).trim().lowercase()) {
            "off", "0", "false", "disabled" -> BinderLoopbackMode.DISABLED

            "phase1", "1" -> BinderLoopbackMode.PHASE1_CORE_SUBSET

            "full", "2", "all" -> BinderLoopbackMode.FULL_SYSTEM_SERVICES

            "stealth" -> if (stealthPolicy.enabled) {
                BinderLoopbackMode.FULL_SYSTEM_SERVICES
            } else {
                BinderLoopbackMode.DISABLED
            }

            else -> BinderLoopbackMode.FULL_SYSTEM_SERVICES
        }

    fun prepareAndInstall(
        mode: BinderLoopbackMode,
        registry: BinderProxyRegistry,
        binderContext: BinderContext,
        dexCacheDir: File? = null,
        logger: ModLabLogger = NoOpModLabLogger,
    ): BinderLoopbackPlan {
        if (mode == BinderLoopbackMode.DISABLED) {
            BinderTransactHookBridge.setEnabled(false)
            BinderLoopbackDispatcher.clear()
            return BinderLoopbackPlan.DISABLED
        }

        val plan = BinderLoopbackInstaller.bindForMode(
            mode = mode,
            registry = registry,
            binderContext = binderContext,
            passthroughGuard = nativePassthroughGuard,
            dexCacheDir = dexCacheDir,
        )
        val hasTarget = plan.boundServices.isNotEmpty() || plan.interceptAllExceptDenylist
        return if (!hasTarget) {
            logger.w(TAG, "No loopback services bound; falling back to classic Java Binder proxies")
            BinderLoopbackPlan.DISABLED
        } else {
            installNativeHook(mode, plan, logger)
        }
    }

    private fun installNativeHook(
        mode: BinderLoopbackMode,
        plan: BinderLoopbackPlan,
        logger: ModLabLogger,
    ): BinderLoopbackPlan {
        val hookResult = BinderTransactHookBridge.install(
            dispatcherClass = BinderLoopbackDispatcher::class.java,
            allowlist = plan.allowlistDescriptors,
            denylist = plan.denylistDescriptors,
            interceptAllExceptDenylist = plan.interceptAllExceptDenylist,
        )
        if (hookResult is AppResult.Failure) {
            logger.w(
                TAG,
                "Native BinderProxy.transactNative hook unavailable; reverting to Java Binder proxies",
                mapOf("mode" to mode.name, "code" to hookResult.error.code),
                hookResult.error.cause,
            )
            BinderLoopbackDispatcher.clear()
            return BinderLoopbackPlan.DISABLED
        }

        logger.i(
            TAG,
            "Stub loopback active",
            mapOf(
                "mode" to mode.name,
                "boundServices" to plan.boundServices.joinToString(","),
                "allowlistSize" to plan.allowlistDescriptors.size.toString(),
                "interceptAll" to plan.interceptAllExceptDenylist.toString(),
                "skipFallbackHook" to plan.skipServiceManagerFallback.toString(),
            ),
        )
        return plan
    }

    private fun readSystemProperty(key: String): String = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        val get = sp.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")
}
