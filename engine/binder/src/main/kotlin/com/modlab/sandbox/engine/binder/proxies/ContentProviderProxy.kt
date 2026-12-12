package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderHookResult
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteOptions
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * Dynamic proxy wrapper for `android.content.IContentProvider` instances returned by AMS.
 *
 * Rewrites Android 15+ [android.content.AttributionSource] chains, guest package names, and
 * mapped [android.net.Uri] authorities by type while isolating each wrapped provider target.
 */
class ContentProviderProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val defaultRewriteOptions: RewriteOptions = PROVIDER_REWRITE_OPTIONS

    init {
        registerInterceptor("asBinder", MethodInterceptor { it.proceed() })
        registerInterceptors(
            "query",
            "insert",
            "bulkInsert",
            "update",
            "delete",
            "call",
            "openFile",
            "openAssetFile",
            "openTypedAssetFile",
            "getType",
            "canonicalize",
            "uncanonicalize",
            "applyBatch",
            interceptor = MethodInterceptor { interceptProviderCall(it) },
        )
    }

    /**
     * Marks this factory proxy active so `ActivityManagerProxy` can wrap `IContentProvider` handles on demand.
     */
    override fun install(): BinderHookResult = markInstalled()

    /**
     * Wraps a concrete `IContentProvider` instance in an isolated dynamic proxy sharing this
     * proxy's type-based interceptors and diagnostic counters.
     */
    fun wrap(provider: Any): AppResult<Any> {
        val interfaces = BinderReflection.collectAllInterfaces(provider.javaClass)
        if (interfaces.isEmpty()) {
            val error = binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "wrap",
                code = BinderErrorCodes.PROXY_CREATION_FAILED,
                message = "IContentProvider target ${provider.javaClass.name} exposes no interfaces",
            )
            return AppResult.Failure(error)
        }
        return try {
            val handler = InvocationHandler { proxy, method, args ->
                invokeOnTarget(provider, proxy, method, args)
            }
            val wrapped = Proxy.newProxyInstance(
                provider.javaClass.classLoader ?: javaClass.classLoader,
                interfaces,
                handler,
            )
            AppResult.Success(wrapped)
        } catch (ex: Exception) {
            val error = binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "wrap",
                code = BinderErrorCodes.PROXY_CREATION_FAILED,
                message = "Failed wrapping IContentProvider ${provider.javaClass.name}",
                cause = ex,
            )
            AppResult.Failure(error)
        }
    }

    private fun interceptProviderCall(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(PROVIDER_REWRITE_OPTIONS)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "IContentProvider.${invocation.method.name} SecurityException degraded safely",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    companion object {
        const val SERVICE_NAME = "content_provider"
        private val PROVIDER_REWRITE_OPTIONS = RewriteOptions(
            rewritePackageNames = true,
            rewriteComponentNames = false,
            rewriteIntents = false,
            rewriteAttributionSources = true,
            rewriteUris = true,
        )
    }
}
