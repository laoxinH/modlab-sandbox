package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * System service proxy for `appwidget` (`com.android.internal.appwidget.IAppWidgetService`)
 * targeting Android 15-17+.
 *
 * Rewrites guest package and `ComponentName` arguments via type-based rewriting and safely
 * degrades cross-package `SecurityException` responses to empty widget results because
 * sandboxed guest apps do not own launcher desktop widgets.
 */
class AppWidgetManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptors(
            "getAppWidgetIds",
            "getInstalledProvidersForPackage",
            "getInstalledProvidersForProfile",
            "getAppWidgetInfo",
            "getAppWidgetIdsForHost",
            "getAppWidgetOptions",
            "updateAppWidgetOptions",
            "updateAppWidgetIds",
            "partiallyUpdateAppWidgetIds",
            "notifyAppWidgetViewDataChanged",
            "startListening",
            "stopListening",
            "allocateAppWidgetId",
            "deleteAppWidgetId",
            "bindAppWidgetId",
            "isBoundWidgetPackage",
            "isRequestPinAppWidgetSupported",
            interceptor = MethodInterceptor { interceptAppWidgetCall(it) },
        )
    }

    private fun interceptAppWidgetCall(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "AppWidgetService.${invocation.method.name} rejected guest; returning empty fallback",
                cause = ex,
            )
            emptyFallbackForReturnType(invocation)
        }
    }

    private fun emptyFallbackForReturnType(invocation: InvocationContext): Any? = when (invocation.method.returnType) {
        IntArray::class.java -> IntArray(0)
        List::class.java -> emptyList<Any>()
        Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> false
        else -> invocation.defaultReturnValue()
    }

    companion object {
        const val SERVICE_NAME = "appwidget"
        private const val STUB_CLASS = "com.android.internal.appwidget.IAppWidgetService\$Stub"
    }
}
