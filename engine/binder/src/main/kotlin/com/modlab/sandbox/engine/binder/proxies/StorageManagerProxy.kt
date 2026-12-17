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
        forceHostPackageArg(invocation)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            // `mount` validates the calling package against the kernel UID. Guest slots run under
            // the host app UID, so a virtual package name that survives argument rewriting makes
            // the service reject the call. Return a typed empty array instead of forwarding the
            // rejected identity or crashing the guest storage bootstrap.
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "StorageManager.getVolumeList rejected guest identity; returning empty list",
                cause = ex,
            )
            emptyArrayFor(invocation)
        }
    }

    private fun forceHostPackageArg(invocation: InvocationContext) {
        val guestPkg = binderContext.guestPackageName
        val hostPkg = binderContext.hostPackageName
        if (guestPkg.isBlank() || guestPkg == hostPkg) return
        for (index in invocation.args.indices) {
            if (invocation.args[index] == guestPkg) {
                invocation.args[index] = hostPkg
            }
        }
    }

    private fun emptyArrayFor(invocation: InvocationContext): Any? {
        val componentType = invocation.method.returnType.componentType ?: return null
        return java.lang.reflect.Array.newInstance(componentType, 0)
    }

    private fun interceptMkdirs(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        rewriteExternalStoragePaths(invocation.args)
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

    private fun rewriteExternalStoragePaths(args: Array<Any?>) {
        val guestPkg = binderContext.guestPackageName
        val hostPkg = binderContext.hostPackageName
        if (guestPkg.isBlank() || guestPkg == hostPkg) return
        for (index in args.indices) {
            val raw = args[index] as? String ?: continue
            val rewritten = rewriteExternalPath(raw, guestPkg, hostPkg)
            if (rewritten != raw) {
                args[index] = rewritten
            }
        }
    }

    private fun rewriteExternalPath(path: String, guestPkg: String, hostPkg: String): String {
        for (segment in EXTERNAL_APP_SEGMENTS) {
            val guestMarker = "$segment$guestPkg"
            if (path.contains(guestMarker)) {
                return path.replace(guestMarker, "$segment$hostPkg")
            }
        }
        return path
    }

    companion object {
        const val SERVICE_NAME = "mount"
        private const val STUB_CLASS = "android.os.storage.IStorageManager\$Stub"
        private val EXTERNAL_APP_SEGMENTS = listOf("/Android/data/", "/Android/obb/", "/Android/media/")
    }
}
