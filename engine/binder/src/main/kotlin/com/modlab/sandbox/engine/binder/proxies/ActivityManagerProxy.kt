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
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptors(
            "startService",
            "stopService",
            "bindService",
            "bindServiceInstance",
            "bindIsolatedService",
            "broadcastIntent",
            "broadcastIntentWithFeature",
            "getIntentSender",
            "getIntentSenderWithFeature",
            interceptor = MethodInterceptor { interceptIntentDispatch(it) },
        )
        registerInterceptors(
            "registerReceiver",
            "registerReceiverWithFeature",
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

    private fun interceptIntentDispatch(invocation: InvocationContext): Any? {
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
        invocation.rewriteArgs()
        val holder = invocation.proceed() ?: return null
        val providerProxy = contentProviderProxy ?: return holder
        wrapContentProviderHolder(holder, providerProxy, invocation.method.name)
        return holder
    }

    private fun wrapContentProviderHolder(holder: Any, providerProxy: ContentProviderProxy, methodName: String) {
        val providerResult = BinderReflection.getFieldValue(holder, holder.javaClass, "provider", SERVICE_NAME)
        val rawProvider = (providerResult as? AppResult.Success)?.data ?: return
        when (val wrapped = providerProxy.wrap(rawProvider)) {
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
