package com.modlab.sandbox.engine.binder.proxies

import android.os.BadParcelableException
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
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * System service proxy for `notification` (`android.app.INotificationManager`) targeting Android 15-17+.
 */
class NotificationManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val iconConverter: NotificationIconConverter? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptor(
            "enqueueNotificationWithTag",
            MethodInterceptor { interceptEnqueueNotification(it) },
        )
        registerInterceptors(
            "createNotificationChannels",
            "createNotificationChannelGroups",
            interceptor = MethodInterceptor { interceptChannelMutation(it) },
        )
        registerInterceptors(
            "cancelNotificationWithTag",
            "cancelAllNotifications",
            "getNotificationChannel",
            "getNotificationChannels",
            "deleteNotificationChannel",
            "deleteNotificationChannelGroup",
            "areNotificationsEnabledForPackage",
            "getAppActiveNotifications",
            "getActiveNotificationsWithAttribution",
            "enqueueToast",
            "cancelToast",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    private fun interceptEnqueueNotification(invocation: InvocationContext): Any? {
        NotificationSanitizer.sanitizeArgs(invocation.args, binderContext, iconConverter)
        invocation.rewriteArgs()
        return runDegradedOnPolicyFailure(invocation)
    }

    private fun interceptChannelMutation(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        return runDegradedOnPolicyFailure(invocation)
    }

    private fun runDegradedOnPolicyFailure(invocation: InvocationContext): Any? = try {
        invocation.proceed()
    } catch (ex: SecurityException) {
        degradeNotificationCall(invocation, ex)
    } catch (ex: IllegalArgumentException) {
        degradeNotificationCall(invocation, ex)
    } catch (ex: BadParcelableException) {
        degradeNotificationCall(invocation, ex)
    }

    private fun degradeNotificationCall(invocation: InvocationContext, cause: Exception): Any? {
        recordInvocationError(
            methodName = invocation.method.name,
            code = BinderErrorCodes.SECURITY_DEGRADED,
            message = "INotificationManager.${invocation.method.name} degraded safely: ${cause.message}",
            cause = cause,
        )
        return invocation.defaultReturnValue()
    }

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        val nmClassResult = BinderReflection.findClass(NOTIFICATION_MANAGER_CLASS, SERVICE_NAME)
        if (nmClassResult is AppResult.Failure) return null
        val nmClass = (nmClassResult as AppResult.Success).data
        val updateResult = BinderReflection.setFieldValue(
            target = null,
            clazz = nmClass,
            fieldName = "sService",
            value = proxyInterface,
            serviceName = SERVICE_NAME,
        )
        return (updateResult as? AppResult.Failure)?.let { failure ->
            binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "onPostInstall",
                code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                message = "ServiceManager hooked, but NotificationManager.sService update failed",
                cause = failure.error.cause,
            )
        }
    }

    companion object {
        const val SERVICE_NAME = "notification"
        private const val STUB_CLASS = "android.app.INotificationManager\$Stub"
        private const val NOTIFICATION_MANAGER_CLASS = "android.app.NotificationManager"
    }
}
