package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteOptions
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * System service proxy for `alarm` (`android.app.IAlarmManager`) targeting Android 15-17+.
 *
 * Rewrites guest `callingPackage` / `AttributionSource` arguments by type and safely degrades
 * cross-package or exact-alarm `SecurityException` responses so background SDKs (e.g. push)
 * cannot crash the guest process.
 */
class AlarmManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS
    override val defaultRewriteOptions: RewriteOptions = RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY

    init {
        registerInterceptors(
            "set",
            "remove",
            "removeWithListener",
            "canScheduleExactAlarms",
            "hasScheduleExactAlarm",
            "getNextAlarmClock",
            "getNextWakeFromIdleTime",
            interceptor = MethodInterceptor { interceptAlarmCall(it) },
        )
    }

    override fun onUnmatchedMethod(invocation: InvocationContext): Any? = interceptAlarmCall(invocation)

    private fun interceptAlarmCall(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "AlarmService.${invocation.method.name} rejected guest; degraded cleanly",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    companion object {
        const val SERVICE_NAME = "alarm"
        private const val STUB_CLASS = "android.app.IAlarmManager\$Stub"
    }
}
