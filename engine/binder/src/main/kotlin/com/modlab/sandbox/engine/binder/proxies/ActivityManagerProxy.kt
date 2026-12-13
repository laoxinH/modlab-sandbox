package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.RewriteOptions
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * Optional hook delegate for `engine:sandbox` to rewrite component intents before AMS dispatch.
 */
fun interface ActivityServiceIntentDelegate {
    fun rewriteIntent(methodName: String, intent: Intent): Intent?
}

/**
 * System service proxy for `activity` (`IActivityManager`) targeting Android 15-17+.
 */
class ActivityManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val contentProviderProxy: ContentProviderProxy? = null,
    private val intentDelegate: ActivityServiceIntentDelegate? = null,
    private val contentProviderResolutionDelegate: ContentProviderResolutionDelegate? = null,
    coldStartConfig: ContentProviderColdStartConfig = ContentProviderColdStartConfig(),
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    private val coldStartHelper = ContentProviderColdStartHelper(
        serviceName = SERVICE_NAME,
        config = coldStartConfig,
    )

    init {
        registerInterceptors(
            "startService",
            "stopService",
            "bindService",
            "bindServiceInstance",
            "bindIsolatedService",
            "broadcastIntent",
            "broadcastIntentWithFeature",
            "broadcastIntentLocked",
            "getIntentSender",
            "getIntentSenderWithFeature",
            interceptor = MethodInterceptor { interceptIntentDispatch(it) },
        )
        registerInterceptors(
            "registerReceiver",
            "registerReceiverWithFeature",
            interceptor = MethodInterceptor { interceptRegisterReceiver(it) },
        )
        registerInterceptors(
            "unbindService",
            "publishService",
            "serviceDoneExecuting",
            "setServiceForeground",
            "checkPermission",
            "checkUriPermission",
            "getRunningAppProcesses",
            "getServices",
            interceptor = RewriteArgsInterceptor(),
        )
        registerInterceptors(
            "getContentProvider",
            "getContentProviderExternal",
            interceptor = MethodInterceptor { interceptContentProviderAcquisition(it) },
        )
    }

    private fun interceptRegisterReceiver(invocation: InvocationContext): Any? {
        BroadcastPermissionSanitizer.stripCustomRegisterReceiverPermission(invocation.args)
        VirtualBroadcastReceiverSupport.wrapRegisteredReceiver(invocation.args)
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptIntentDispatch(invocation: InvocationContext): Any? {
        if (invocation.method.name.startsWith("broadcastIntent")) {
            BroadcastPermissionSanitizer.stripCustomBroadcastPermissions(invocation.args)
        }
        val delegate = intentDelegate
        var anyIntentRewrittenByDelegate = false
        if (delegate != null) {
            for (index in invocation.args.indices) {
                val intent = invocation.args[index] as? Intent ?: continue
                val mapped = delegate.rewriteIntent(invocation.method.name, intent)
                if (mapped != null) {
                    invocation.args[index] = mapped
                    anyIntentRewrittenByDelegate = true
                }
            }
        }
        val options = if (anyIntentRewrittenByDelegate) {
            RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY
        } else {
            RewriteOptions.DEFAULT
        }
        invocation.rewriteArgs(options)
        return invocation.proceed()
    }

    private fun interceptContentProviderAcquisition(invocation: InvocationContext): Any? {
        val resolved = resolveAndRewriteProviderAuthority(invocation)
        invocation.rewriteArgs()
        val initialHolder = invocation.proceed() ?: return null
        val holder = if (resolved != null) {
            coldStartHelper.awaitPublishedHolder(
                invocation = invocation,
                initialHolder = initialHolder,
                resolved = resolved,
                onDiagnostic = { methodName, code, message, cause ->
                    recordInvocationError(
                        methodName = methodName,
                        code = code,
                        message = message,
                        cause = cause,
                    )
                },
            )
        } else {
            initialHolder
        }
        if (holder != null) {
            contentProviderProxy?.let { providerProxy ->
                wrapContentProviderHolder(holder, providerProxy, invocation.method.name, resolved?.guestAuthority)
            }
        }
        return holder
    }

    private fun resolveAndRewriteProviderAuthority(invocation: InvocationContext): ResolvedStubProvider? {
        val delegate = contentProviderResolutionDelegate ?: return null
        val primary = findMatchingAuthority(invocation, delegate, allowGuestPackageName = false)
        return primary ?: findMatchingAuthority(invocation, delegate, allowGuestPackageName = true)
    }

    private fun findMatchingAuthority(
        invocation: InvocationContext,
        delegate: ContentProviderResolutionDelegate,
        allowGuestPackageName: Boolean,
    ): ResolvedStubProvider? {
        val stringIndices = invocation.args.indices.filter { invocation.args[it] is String }
        for (index in stringIndices) {
            val candidate = invocation.args[index] as? String ?: continue
            val isSkipped = if (allowGuestPackageName) {
                candidate != binderContext.guestPackageName ||
                    (stringIndices.size >= 2 && index == stringIndices.first())
            } else {
                shouldSkipAuthorityCandidate(candidate)
            }
            if (!isSkipped) {
                val resolved = delegate.resolveStubProvider(candidate)
                if (resolved != null) {
                    invocation.args[index] = resolved.stubAuthority
                    return resolved
                }
            }
        }
        return null
    }

    private fun shouldSkipAuthorityCandidate(candidate: String): Boolean {
        if (candidate.isBlank()) return true
        if (candidate == binderContext.hostPackageName || candidate == binderContext.guestPackageName) return true
        val hostProcessPrefix = "${binderContext.hostPackageName}:"
        val guestProcessPrefix = "${binderContext.guestPackageName}:"
        return candidate.startsWith(hostProcessPrefix) || candidate.startsWith(guestProcessPrefix)
    }

    private fun wrapContentProviderHolder(
        holder: Any,
        providerProxy: ContentProviderProxy,
        methodName: String,
        targetGuestAuthority: String?,
    ) {
        val providerResult = BinderReflection.getFieldValue(holder, holder.javaClass, "provider", SERVICE_NAME)
        val rawProvider = (providerResult as? AppResult.Success)?.data ?: return
        when (val wrapped = providerProxy.wrap(rawProvider, targetGuestAuthority = targetGuestAuthority)) {
            is AppResult.Success -> {
                val setResult = BinderReflection.setFieldValue(
                    target = holder,
                    clazz = holder.javaClass,
                    fieldName = "provider",
                    value = wrapped.data,
                    serviceName = SERVICE_NAME,
                )
                if (setResult is AppResult.Failure) {
                    recordInvocationError(
                        methodName = methodName,
                        code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                        message = "Unable to replace ContentProviderHolder.provider",
                        cause = setResult.error.cause,
                    )
                }
            }

            is AppResult.Failure -> {
                recordInvocationError(
                    methodName = methodName,
                    code = wrapped.error.code,
                    message = wrapped.error.message,
                    cause = wrapped.error.cause,
                )
            }
        }
    }

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        val amClassResult = BinderReflection.findClass(ACTIVITY_MANAGER_CLASS, SERVICE_NAME)
        if (amClassResult is AppResult.Failure) return null
        val amClass = (amClassResult as AppResult.Success).data
        val singletonResult = BinderReflection.getFieldValue(null, amClass, "IActivityManagerSingleton", SERVICE_NAME)
        val singleton = (singletonResult as? AppResult.Success)?.data ?: return null
        val updateResult = BinderReflection.setFieldValue(
            target = singleton,
            clazz = singleton.javaClass,
            fieldName = "mInstance",
            value = proxyInterface,
            serviceName = SERVICE_NAME,
        )
        return (updateResult as? AppResult.Failure)?.let { failure ->
            binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "onPostInstall",
                code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                message = "ServiceManager hooked, but IActivityManagerSingleton.mInstance update failed",
                cause = failure.error.cause,
            )
        }
    }

    companion object {
        const val SERVICE_NAME = "activity"
        private const val STUB_CLASS = "android.app.IActivityManager\$Stub"
        private const val ACTIVITY_MANAGER_CLASS = "android.app.ActivityManager"
    }
}
