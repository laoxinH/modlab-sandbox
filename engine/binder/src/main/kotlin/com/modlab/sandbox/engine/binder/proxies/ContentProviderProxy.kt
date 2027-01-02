package com.modlab.sandbox.engine.binder.proxies

import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.net.Uri
import android.os.Bundle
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
import com.modlab.sandbox.engine.binder.loopback.BinderLoopbackDispatcher
import com.modlab.sandbox.engine.binder.loopback.LocalInterfaceBinder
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
    private val uriTransformer: ContentProviderUriTransformer? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    private val activeTargetAuthority = ThreadLocal<String?>()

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
     * Marks this factory proxy active and sweeps any pre-cached `IContentProvider` handles in
     * `android.provider.Settings` and `ActivityThread.mProviderMap` so early framework calls
     * (e.g. `PhoneWindow.<init>` -> `Settings.Global.getInt`) route through this proxy.
     */
    override fun install(): BinderHookResult {
        CachedContentProviderPatcher.patchAll(this, binderContext.hostPackageName)
        return markInstalled()
    }

    internal fun encodeGuestUri(uri: Uri): Uri = uriTransformer?.encodeGuestUri(uri) ?: uri

    /**
     * Wraps a concrete `IContentProvider` instance in an isolated dynamic proxy sharing this
     * proxy's type-based interceptors and diagnostic counters.
     */
    fun wrap(provider: Any, targetGuestAuthority: String? = null): AppResult<Any> {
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
            var localBinder: android.os.IBinder? = null
            val handler = InvocationHandler { proxy, method, args ->
                if (method.name == "asBinder" && BinderLoopbackDispatcher.isActive()) {
                    localBinder ?: LocalInterfaceBinder.wrapOrFallback(
                        rawTarget = provider,
                        wrappedProxy = proxy,
                        descriptor = PROVIDER_INTERFACE,
                    ).also { localBinder = it } ?: invokeWithTargetAuthority(
                        provider,
                        proxy,
                        method,
                        args,
                        targetGuestAuthority,
                    )
                } else {
                    invokeWithTargetAuthority(provider, proxy, method, args, targetGuestAuthority)
                }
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

    private fun invokeWithTargetAuthority(
        provider: Any,
        proxy: Any,
        method: java.lang.reflect.Method,
        args: Array<Any?>?,
        targetGuestAuthority: String?,
    ): Any? {
        val previous = activeTargetAuthority.get()
        if (targetGuestAuthority != null) {
            activeTargetAuthority.set(targetGuestAuthority)
        } else {
            activeTargetAuthority.remove()
        }
        return try {
            invokeOnTarget(provider, proxy, method, args)
        } finally {
            if (previous != null) {
                activeTargetAuthority.set(previous)
            } else {
                activeTargetAuthority.remove()
            }
        }
    }

    private fun interceptProviderCall(invocation: InvocationContext): Any? {
        val transformer = uriTransformer
        if (transformer != null) {
            if (invocation.method.name in CALL_ARG_REWRITE_METHODS) {
                applyCallArgumentRewrite(invocation, transformer, activeTargetAuthority.get())
            }
            invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
            transformIncomingUriArgs(invocation.args, transformer)
        } else {
            invocation.rewriteArgs(PROVIDER_REWRITE_OPTIONS)
        }
        return try {
            val result = invocation.proceed()
            transformReturnValue(result, transformer)
        } catch (ex: SecurityException) {
            if (isReadOnlyLegacySettingsRestriction(invocation, ex)) {
                return Bundle()
            }
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "IContentProvider.${invocation.method.name} SecurityException degraded safely",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    private fun isReadOnlyLegacySettingsRestriction(invocation: InvocationContext, ex: SecurityException): Boolean {
        if (invocation.method.name != "call") return false
        val stringArgs = invocation.args.filterIsInstance<String>()
        val isSettingsGet = stringArgs.any { it == SETTINGS_AUTHORITY } &&
            stringArgs.any { it in READ_ONLY_SETTINGS_CALL_METHODS }
        if (isSettingsGet) return true
        val message = ex.message.orEmpty()
        return message.contains("Settings key:", ignoreCase = true) &&
            message.contains("targetSdkVersion", ignoreCase = true)
    }

    private fun transformIncomingUriArgs(args: Array<Any?>, transformer: ContentProviderUriTransformer) {
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Uri -> {
                    val encoded = transformer.encodeGuestUri(arg)
                    if (encoded !== arg) {
                        args[index] = encoded
                    }
                }

                is Array<*> -> transformUriArray(arg, transformer)

                is List<*> -> transformContentProviderOperations(arg, transformer)
            }
        }
    }

    private fun transformUriArray(array: Array<*>, transformer: ContentProviderUriTransformer) {
        if (!array.isArrayOf<Uri>()) return
        @Suppress("UNCHECKED_CAST")
        val uris = array as Array<Uri?>
        for (index in uris.indices) {
            val uri = uris[index] ?: continue
            val encoded = transformer.encodeGuestUri(uri)
            if (encoded !== uri) {
                uris[index] = encoded
            }
        }
    }

    private fun transformContentProviderOperations(list: List<*>, transformer: ContentProviderUriTransformer) {
        for (item in list) {
            val op = item as? ContentProviderOperation
            val currentUri = op?.let {
                (
                    BinderReflection.getFieldValue(
                        it,
                        ContentProviderOperation::class.java,
                        "mUri",
                        SERVICE_NAME,
                    ) as? AppResult.Success
                    )
                    ?.data as? Uri
            }
            if (op != null && currentUri != null) {
                val encoded = transformer.encodeGuestUri(currentUri)
                if (encoded !== currentUri) {
                    BinderReflection.setFieldValue(
                        target = op,
                        clazz = ContentProviderOperation::class.java,
                        fieldName = "mUri",
                        value = encoded,
                        serviceName = SERVICE_NAME,
                    )
                }
            }
        }
    }

    private fun applyCallArgumentRewrite(
        invocation: InvocationContext,
        transformer: ContentProviderUriTransformer,
        targetGuestAuthority: String?,
    ) {
        val rewritten = transformer.rewriteCallArguments(
            methodName = invocation.method.name,
            args = invocation.args,
            paramTypes = invocation.method.parameterTypes,
            targetGuestAuthority = targetGuestAuthority,
        )
        if (rewritten !== invocation.args) {
            val limit = minOf(rewritten.size, invocation.args.size)
            rewritten.copyInto(invocation.args, destinationOffset = 0, startIndex = 0, endIndex = limit)
        }
    }

    private fun transformReturnValue(result: Any?, transformer: ContentProviderUriTransformer?): Any? {
        if (transformer == null || result == null) return result
        if (result is Uri) {
            return transformer.decodeStubUri(result)
        }
        if (result is Array<*> && result.isArrayOf<ContentProviderResult>()) {
            decodeContentProviderResults(result, transformer)
        }
        return result
    }

    private fun decodeContentProviderResults(results: Array<*>, transformer: ContentProviderUriTransformer) {
        for (item in results) {
            val entry = item as? ContentProviderResult
            val currentUri = entry?.let {
                (
                    BinderReflection.getFieldValue(
                        it,
                        ContentProviderResult::class.java,
                        "uri",
                        SERVICE_NAME,
                    ) as? AppResult.Success
                    )
                    ?.data as? Uri
            }
            if (entry != null && currentUri != null) {
                val decoded = transformer.decodeStubUri(currentUri)
                if (decoded !== currentUri) {
                    BinderReflection.setFieldValue(
                        target = entry,
                        clazz = ContentProviderResult::class.java,
                        fieldName = "uri",
                        value = decoded,
                        serviceName = SERVICE_NAME,
                    )
                }
            }
        }
    }

    companion object {
        const val SERVICE_NAME = "content_provider"
        private const val PROVIDER_INTERFACE = "android.content.IContentProvider"
        private const val SETTINGS_AUTHORITY = "settings"
        private val READ_ONLY_SETTINGS_CALL_METHODS: Set<String> = setOf("GET_secure", "GET_global", "GET_system")
        private val CALL_ARG_REWRITE_METHODS: Set<String> = setOf("call", "applyBatch")
        private val PROVIDER_REWRITE_OPTIONS = RewriteOptions(
            rewritePackageNames = true,
            rewriteComponentNames = false,
            rewriteIntents = false,
            rewriteAttributionSources = true,
            rewriteUris = true,
        )
    }
}
