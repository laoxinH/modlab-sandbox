package com.modlab.sandbox.engine.binder.proxies

import android.net.Uri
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
        if (hasUnmappedGuestPrivateUri(invocation.args)) {
            return invocation.defaultReturnValue()
        }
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

    private fun hasUnmappedGuestPrivateUri(args: Array<Any?>): Boolean {
        val fallbackAuthority = binderContext.authorityMappings.values.firstOrNull()
        var foundUnmappedPrivateUri = false
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Uri -> if (isGuestPrivateAuthority(arg.authority)) {
                    if (fallbackAuthority != null) {
                        args[index] = arg.buildUpon().authority(fallbackAuthority).build()
                    } else {
                        foundUnmappedPrivateUri = true
                    }
                }

                is Array<*> -> if (rewriteOrFlagPrivateUriArray(arg, fallbackAuthority)) {
                    foundUnmappedPrivateUri = true
                }
            }
        }
        return foundUnmappedPrivateUri
    }

    private fun rewriteOrFlagPrivateUriArray(array: Array<*>, fallbackAuthority: String?): Boolean {
        if (!array.isArrayOf<Uri>()) return false
        @Suppress("UNCHECKED_CAST")
        val uris = array as Array<Uri?>
        var foundUnmapped = false
        for (index in uris.indices) {
            val uri = uris[index]
            if (uri != null && isGuestPrivateAuthority(uri.authority)) {
                if (fallbackAuthority != null) {
                    uris[index] = uri.buildUpon().authority(fallbackAuthority).build()
                } else {
                    foundUnmapped = true
                }
            }
        }
        return foundUnmapped
    }

    private fun isGuestPrivateAuthority(authority: String?): Boolean {
        if (authority.isNullOrBlank()) return false
        val guestPkg = binderContext.guestPackageName
        return authority == guestPkg || authority.startsWith("$guestPkg.")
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
