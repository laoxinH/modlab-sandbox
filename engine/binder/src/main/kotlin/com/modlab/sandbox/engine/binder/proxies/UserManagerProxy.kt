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
 * System service proxy for `user` (`android.os.IUserManager`) targeting Android 15-17+.
 */
class UserManagerProxy(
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
            "getApplicationRestrictions",
            "getApplicationRestrictionsForUser",
            "setApplicationRestrictions",
            "getUserRestrictions",
            "hasUserRestriction",
            "isUserUnlocked",
            "isUserRunning",
            "getUserName",
            "getUserSerialNumber",
            "getProfileIds",
            interceptor = RewriteArgsInterceptor(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY),
        )
        registerInterceptors(
            "getUsers",
            "getProfiles",
            "getProfileParent",
            interceptor = MethodInterceptor { interceptPrivilegedUserQuery(it) },
        )
    }

    private fun interceptPrivilegedUserQuery(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "UserManager.${invocation.method.name} denied; returning safe empty fallback",
                cause = ex,
            )
            if (List::class.java.isAssignableFrom(invocation.method.returnType)) {
                emptyList<Any>()
            } else {
                invocation.defaultReturnValue()
            }
        }
    }

    companion object {
        const val SERVICE_NAME = "user"
        private const val STUB_CLASS = "android.os.IUserManager\$Stub"
    }
}
