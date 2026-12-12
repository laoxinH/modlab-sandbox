package com.modlab.sandbox.engine.binder.proxies

import android.content.pm.PackageManager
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
 * System service proxy for `permissionmgr` (`IPermissionManager`) targeting Android 15-17+.
 */
class PermissionManagerProxy(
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
            "checkPermission",
            "checkUidPermission",
            "getPermissionFlags",
            interceptor = MethodInterceptor { interceptPermissionCheck(it) },
        )
        registerInterceptors(
            "shouldShowRequestPermissionRationale",
            "startOneTimePermissionSession",
            "stopOneTimePermissionSession",
            "isPermissionRevokedByPolicy",
            "getAllPermissionGroups",
            "getPermissionInfo",
            interceptor = RewriteArgsInterceptor(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY),
        )
    }

    private fun interceptPermissionCheck(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "PermissionManager rejected guest identity; returning DENIED fallback",
                cause = ex,
            )
            if (invocation.method.returnType == Int::class.javaPrimitiveType) {
                PackageManager.PERMISSION_DENIED
            } else {
                invocation.defaultReturnValue()
            }
        }
    }

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        val atClassResult = BinderReflection.findClass(ACTIVITY_THREAD_CLASS, SERVICE_NAME)
        if (atClassResult is AppResult.Failure) return null
        val atClass = (atClassResult as AppResult.Success).data
        val updateResult = BinderReflection.setFieldValue(
            target = null,
            clazz = atClass,
            fieldName = "sPermissionManager",
            value = proxyInterface,
            serviceName = SERVICE_NAME,
        )
        return (updateResult as? AppResult.Failure)?.let { failure ->
            binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "onPostInstall",
                code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                message = "ServiceManager hooked, but ActivityThread.sPermissionManager update failed",
                cause = failure.error.cause,
            )
        }
    }

    companion object {
        const val SERVICE_NAME = "permissionmgr"
        private const val STUB_CLASS = "android.permission.IPermissionManager\$Stub"
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
    }
}
