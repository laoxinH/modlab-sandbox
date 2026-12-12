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
 * System service proxy for `content` (`android.content.IContentService`) targeting Android 15-17+.
 */
class ContentServiceProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS
    override val defaultRewriteOptions: RewriteOptions = CONTENT_REWRITE_OPTIONS

    init {
        registerInterceptors(
            "registerContentObserver",
            "notifyChange",
            "notifyChangeForDevice",
            interceptor = MethodInterceptor { interceptContentNotification(it) },
        )
        registerInterceptors(
            "unregisterContentObserver",
            "requestSync",
            "cancelSync",
            "getIsSyncable",
            "getSyncAutomatically",
            "setSyncAutomatically",
            interceptor = RewriteArgsInterceptor(CONTENT_REWRITE_OPTIONS),
        )
    }

    private fun interceptContentNotification(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(CONTENT_REWRITE_OPTIONS)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "ContentService rejected observer/notify for guest URI; degraded safely",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    companion object {
        const val SERVICE_NAME = "content"
        private const val STUB_CLASS = "android.content.IContentService\$Stub"
        private val CONTENT_REWRITE_OPTIONS = RewriteOptions(
            rewritePackageNames = true,
            rewriteComponentNames = false,
            rewriteIntents = false,
            rewriteAttributionSources = true,
            rewriteUris = true,
        )
    }
}
