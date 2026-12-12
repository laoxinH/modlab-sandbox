package com.modlab.sandbox.engine.binder.proxies

import android.os.storage.StorageVolume
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.RewriteOptions
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * Optional delegate mounted by `engine:sandbox` to supply isolated virtual [StorageVolume] entries.
 */
fun interface StorageVolumeDelegate {
    fun getVolumeList(packageName: String?): Array<StorageVolume>?
}

/**
 * System service proxy for `mount` (`android.os.storage.IStorageManager`) targeting Android 15-17+.
 */
class StorageManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val volumeDelegate: StorageVolumeDelegate? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS
    override val defaultRewriteOptions: RewriteOptions = RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY

    init {
        registerInterceptor("getVolumeList", MethodInterceptor { interceptGetVolumeList(it) })
        registerInterceptor("mkdirs", MethodInterceptor { interceptMkdirs(it) })
        registerInterceptors(
            "fixupAppDir",
            "getMountedObbPath",
            "mountObb",
            "unmountObb",
            "isObbMounted",
            interceptor = RewriteArgsInterceptor(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY),
        )
    }

    private fun interceptGetVolumeList(invocation: InvocationContext): Any? {
        val delegate = volumeDelegate
        if (delegate != null) {
            val queriedPkg = invocation.firstArgOfType(String::class.java)
            val virtualVolumes = delegate.getVolumeList(queriedPkg)
            if (virtualVolumes != null) return virtualVolumes
        }
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return invocation.proceed()
    }

    private fun interceptMkdirs(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "StorageManager.mkdirs rejected guest identity; returning 0 fallback",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    companion object {
        const val SERVICE_NAME = "mount"
        private const val STUB_CLASS = "android.os.storage.IStorageManager\$Stub"
    }
}
