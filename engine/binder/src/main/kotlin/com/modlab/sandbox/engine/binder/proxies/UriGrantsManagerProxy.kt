package com.modlab.sandbox.engine.binder.proxies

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
 * System service proxy for `uri_grants` (`IUriGrantsManager`) targeting Android 15-17+.
 *
 * Rewrites guest package names via type-based argument rewriting so SAF persisted URI permission
 * queries (`ContentResolver.getPersistedUriPermissions`, `takePersistableUriPermission`, etc.)
 * match the host sandbox UID without throwing `SecurityException`.
 */
class UriGrantsManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val uriTransformer: ContentProviderUriTransformer? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptors(
            "getUriPermissions",
            "takePersistableUriPermission",
            "releasePersistableUriPermission",
            "clearGrantedUriPermissions",
            "getGrantedUriPermissions",
            interceptor = RewriteArgsInterceptor(),
        )
        registerInterceptor(
            "grantUriPermissionFromOwner",
            interceptor = MethodInterceptor { interceptGrantFromOwner(it) },
        )
    }

    private fun interceptGrantFromOwner(invocation: InvocationContext): Any? {
        uriTransformer?.let { transformer ->
            UriPermissionGrantHelper.rewriteUriArgs(invocation.args, transformer::encodeGuestUri)
        }
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "IUriGrantsManager.${invocation.method.name} SecurityException degraded safely",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        val managerClassResult = BinderReflection.findClass(URI_GRANTS_MANAGER_CLASS, SERVICE_NAME)
        if (managerClassResult is AppResult.Failure) return null
        val managerClass = (managerClassResult as AppResult.Success).data
        val singletonResult = BinderReflection.getFieldValue(
            target = null,
            clazz = managerClass,
            fieldName = SINGLETON_FIELD,
            serviceName = SERVICE_NAME,
        )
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
                message = "ServiceManager hooked, but IUriGrantsManagerSingleton.mInstance update failed",
                cause = failure.error.cause,
            )
        }
    }

    companion object {
        const val SERVICE_NAME = "uri_grants"
        private const val STUB_CLASS = "android.app.IUriGrantsManager\$Stub"
        private const val URI_GRANTS_MANAGER_CLASS = "android.app.UriGrantsManager"
        private const val SINGLETON_FIELD = "IUriGrantsManagerSingleton"
    }
}
