package com.modlab.sandbox.engine.binder.proxies

import android.app.AppOpsManager
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteOptions
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * System service proxy for `appops` (`IAppOpsService`) targeting Android 15-17+.
 *
 * Rewrites guest package names and [android.content.AttributionSource] chains by type so host UID
 * checks pass, degrading cleanly with structured [com.modlab.sandbox.core.error.EngineError.Binder]
 * diagnostics if the system rejects a mismatched UID.
 */
class AppOpsManagerProxy(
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
            "checkOperation",
            "checkOperationForDevice",
            "checkPackage",
            "checkAudioOperation",
            "checkSyncOperation",
            "noteOperation",
            "noteProxyOperation",
            "startOperation",
            "startProxyOperation",
            interceptor = MethodInterceptor { interceptOperationCheck(it) },
        )
        registerInterceptors(
            "finishOperation",
            "finishProxyOperation",
            interceptor = MethodInterceptor { interceptFinishOperation(it) },
        )
    }

    private fun interceptOperationCheck(invocation: InvocationContext): Any? {
        if (isRequestInstallPackagesOp(invocation.args)) {
            return fallbackForOperationCheck(invocation)
        }
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "AppOps SecurityException for guest package; degrading to MODE_ALLOWED",
                cause = ex,
            )
            fallbackForOperationCheck(invocation)
        }
    }

    private fun interceptFinishOperation(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "AppOps finishOperation SecurityException ignored after diagnostic report",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    private fun fallbackForOperationCheck(invocation: InvocationContext): Any? {
        val returnType = invocation.method.returnType
        return if (returnType == Int::class.javaPrimitiveType || returnType == Int::class.javaObjectType) {
            AppOpsManager.MODE_ALLOWED
        } else {
            invocation.defaultReturnValue()
        }
    }

    private fun isRequestInstallPackagesOp(args: Array<Any?>): Boolean = args.any { arg ->
        (arg is Int && arg == OP_REQUEST_INSTALL_PACKAGES) ||
            (arg is String && arg == OPSTR_REQUEST_INSTALL_PACKAGES)
    }

    companion object {
        const val SERVICE_NAME = "appops"
        private const val STUB_CLASS = "com.android.internal.app.IAppOpsService\$Stub"
        private const val OP_REQUEST_INSTALL_PACKAGES = 66
        private const val OPSTR_REQUEST_INSTALL_PACKAGES = "android:request_install_packages"
    }
}
