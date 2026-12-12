package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.RewriteOptions
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * System service proxy for `connectivity` (`android.net.IConnectivityManager`) targeting Android 15-17+.
 */
class ConnectivityManagerProxy(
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
            "getActiveNetwork",
            "getActiveNetworkInfo",
            "getActiveNetworkInfoForUid",
            "getAllNetworkInfo",
            "getNetworkCapabilities",
            "getLinkProperties",
            "getAllNetworks",
            interceptor = MethodInterceptor { interceptNetworkQuery(it) },
        )
        registerInterceptors(
            "registerNetworkCallback",
            "listenForNetwork",
            "requestNetwork",
            "pendingRequestForNetwork",
            "releaseNetworkRequest",
            "reportNetworkConnectivity",
            interceptor = RewriteArgsInterceptor(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY),
        )
    }

    private fun interceptNetworkQuery(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "ConnectivityManager.${invocation.method.name} denied; degrading to empty/null",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    companion object {
        const val SERVICE_NAME = "connectivity"
        private const val STUB_CLASS = "android.net.IConnectivityManager\$Stub"
    }
}
