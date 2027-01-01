package com.modlab.sandbox.engine.binder.proxies

import android.content.ComponentName
import android.content.Intent
import android.content.pm.VersionedPackage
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
 * Optional virtual package resolver mounted by `engine:sandbox` to serve guest package metadata.
 */
interface VirtualPackageDelegate {
    fun resolvePackageQuery(methodName: String, packageName: String, args: Array<Any?>): Any? = null

    fun resolveComponentQuery(methodName: String, component: ComponentName, args: Array<Any?>): Any? = null

    fun resolveIntentQuery(methodName: String, intent: Intent, args: Array<Any?>): Any? = null

    fun resolveHasSigningCertificate(packageName: String, certificate: ByteArray, type: Int): Boolean? = null

    fun resolveInstallSourceInfo(packageName: String): Any? = null

    fun resolvePackagesForUid(uid: Int): Array<String>? = null

    fun resolvePackageUid(packageName: String): Int? = null

    fun resolveContentProvider(authority: String, args: Array<Any?>): Any? = null

    fun filterInstalledResult(methodName: String, result: Any?): Any? = result

    fun isHiddenPackage(packageName: String): Boolean = false
}

/**
 * System service proxy for `package` (`IPackageManager`) targeting Android 15-17+.
 */
class PackageManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val virtualPackageDelegate: VirtualPackageDelegate? = null,
    private val packageInstallerProxy: PackageInstallerProxy? = null,
    private val legacyStorageBridge: LegacyStoragePermissionBridge? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptors(
            "getPackageInfo",
            "getPackageInfoVersioned",
            "getApplicationInfo",
            "getInstallerPackageName",
            interceptor = MethodInterceptor { interceptPackageQuery(it) },
        )
        registerInterceptor("getInstallSourceInfo") { interceptInstallSourceInfo(it) }
        registerInterceptor("getPackagesForUid") { interceptPackagesForUid(it) }
        registerInterceptors(
            "getPackageUid",
            "getPackageUidAsUser",
            interceptor = MethodInterceptor { interceptPackageUid(it) },
        )
        registerInterceptor("getNameForUid") { interceptNameForUid(it) }
        registerInterceptor("resolveContentProvider") { interceptResolveContentProvider(it) }
        registerInterceptor("hasSigningCertificate") { interceptHasSigningCertificate(it) }
        registerInterceptors(
            "getInstalledPackages",
            "getInstalledApplications",
            interceptor = MethodInterceptor { interceptInstalledListQuery(it) },
        )
        registerInterceptors(
            "getActivityInfo",
            "getReceiverInfo",
            "getServiceInfo",
            "getProviderInfo",
            interceptor = MethodInterceptor { interceptComponentQuery(it) },
        )
        registerInterceptors(
            "resolveIntent",
            "queryIntentActivities",
            "queryIntentServices",
            "queryIntentReceivers",
            "queryIntentContentProviders",
            "resolveService",
            interceptor = MethodInterceptor { interceptIntentQuery(it) },
        )
        registerInterceptors(
            "setComponentEnabledSetting",
            "setComponentEnabledSettings",
            "getComponentEnabledSetting",
            interceptor = MethodInterceptor { interceptComponentEnabledSetting(it) },
        )
        registerInterceptor("queryContentProviders", RewriteArgsInterceptor())
        registerInterceptors(
            "checkPermission",
            "checkUidPermission",
            interceptor = MethodInterceptor { inv ->
                legacyStorageBridge?.interceptCheckPermissionOrProceed(inv) ?: RewriteArgsInterceptor().intercept(inv)
            },
        )
        registerInterceptor("canRequestPackageInstalls") { interceptCanRequestPackageInstalls(it) }
        registerInterceptor("getPackageInstaller") { interceptGetPackageInstaller(it) }
    }

    private fun interceptCanRequestPackageInstalls(invocation: InvocationContext): Any? {
        val queriedPackage = invocation.firstArgOfType(String::class.java)
        val isVirtualGuest = queriedPackage == binderContext.guestPackageName ||
            (queriedPackage != null && virtualPackageDelegate?.resolvePackageUid(queriedPackage) != null)
        return if (isVirtualGuest) {
            true
        } else {
            invocation.rewriteArgs()
            invocation.proceed()
        }
    }

    private fun interceptGetPackageInstaller(invocation: InvocationContext): Any? {
        val rawInstaller = invocation.proceed() ?: return null
        return packageInstallerProxy?.wrap(rawInstaller) ?: rawInstaller
    }

    private fun interceptComponentEnabledSetting(invocation: InvocationContext): Any? {
        val isGuestComponent = isGuestComponentEnabledTarget(invocation)
        return if (isGuestComponent) {
            if (invocation.method.name == "getComponentEnabledSetting") {
                COMPONENT_ENABLED_STATE_DEFAULT
            } else {
                null
            }
        } else {
            invocation.rewriteArgs()
            invocation.proceed()
        }
    }

    private fun isGuestComponentEnabledTarget(invocation: InvocationContext): Boolean {
        val component = invocation.firstArgOfType(ComponentName::class.java)
        if (component != null) {
            return component.packageName == binderContext.guestPackageName
        }
        val settings = invocation.firstArgOfType(List::class.java) ?: return false
        return settings.any { entry ->
            extractSettingComponentName(entry)?.packageName == binderContext.guestPackageName
        }
    }

    private fun extractSettingComponentName(entry: Any?): ComponentName? = when (entry) {
        is ComponentName -> entry

        is android.content.pm.PackageManager.ComponentEnabledSetting -> entry.componentName

        null -> null

        else -> runCatching {
            entry.javaClass.getMethod("getComponentName").invoke(entry) as? ComponentName
        }.getOrNull()
    }

    private fun interceptPackageQuery(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val queriedPackage = invocation.firstArgOfType(String::class.java)
            ?: invocation.firstArgOfType(VersionedPackage::class.java)?.packageName
        if (delegate != null && queriedPackage != null) {
            if (delegate.isHiddenPackage(queriedPackage)) return null
            val virtualResult = delegate.resolvePackageQuery(invocation.method.name, queriedPackage, invocation.args)
            if (virtualResult != null) return virtualResult
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptInstallSourceInfo(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val queriedPackage = invocation.firstArgOfType(String::class.java)
        if (delegate != null && queriedPackage != null) {
            if (delegate.isHiddenPackage(queriedPackage)) return null
            val resolved = delegate.resolveInstallSourceInfo(queriedPackage)
                ?: delegate.resolvePackageQuery(invocation.method.name, queriedPackage, invocation.args)
            if (resolved != null) return resolved
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptPackagesForUid(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val uid = extractIntArg(invocation)
        if (delegate != null && uid != null) {
            val resolved = delegate.resolvePackagesForUid(uid)
            if (resolved != null) return resolved
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptPackageUid(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val queriedPackage = invocation.firstArgOfType(String::class.java)
        val virtualUid = if (delegate != null && queriedPackage != null) {
            if (delegate.isHiddenPackage(queriedPackage)) -1 else delegate.resolvePackageUid(queriedPackage)
        } else {
            null
        }
        return if (virtualUid != null) {
            virtualUid
        } else {
            invocation.rewriteArgs()
            invocation.proceed()
        }
    }

    private fun interceptNameForUid(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val uid = extractIntArg(invocation)
        if (delegate != null && uid != null) {
            val resolved = delegate.resolvePackagesForUid(uid)?.firstOrNull()
            if (!resolved.isNullOrBlank()) return resolved
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptResolveContentProvider(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val authority = invocation.firstArgOfType(String::class.java)
        if (delegate != null && !authority.isNullOrBlank()) {
            val resolved = delegate.resolveContentProvider(authority, invocation.args)
            if (resolved != null) return resolved
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptHasSigningCertificate(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val queriedPackage = invocation.firstArgOfType(String::class.java)
        val certificate = invocation.firstArgOfType(ByteArray::class.java)
        val certType = extractIntArg(invocation)
        if (delegate != null && queriedPackage != null) {
            if (delegate.isHiddenPackage(queriedPackage)) return false
            if (certificate != null && certType != null) {
                val resolved = delegate.resolveHasSigningCertificate(queriedPackage, certificate, certType)
                if (resolved != null) return resolved
            }
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptInstalledListQuery(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        return applyInstalledResultFilter(invocation.method.name, invocation.proceed())
    }

    private fun interceptComponentQuery(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val component = invocation.firstArgOfType(ComponentName::class.java)
        if (delegate != null && component != null) {
            if (delegate.isHiddenPackage(component.packageName)) return null
            val virtualResult = delegate.resolveComponentQuery(invocation.method.name, component, invocation.args)
            if (virtualResult != null) return virtualResult
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptIntentQuery(invocation: InvocationContext): Any? {
        val delegate = virtualPackageDelegate
        val intent = invocation.firstArgOfType(Intent::class.java)
        val isListQuery = invocation.method.name in FILTERED_INTENT_QUERY_METHODS
        if (delegate != null && intent != null) {
            val virtualResult = delegate.resolveIntentQuery(invocation.method.name, intent, invocation.args)
            if (virtualResult != null) return virtualResult
            val explicitPkg = intent.component?.packageName ?: intent.`package`
            if (shouldShortCircuitUnmatchedIntentQuery(delegate, explicitPkg)) {
                return if (isListQuery) ParceledListSliceFilter.wrapAsParceledListSlice(emptyList<Any>()) else null
            }
        }
        invocation.rewriteArgs()
        val result = invocation.proceed()
        return when {
            isListQuery -> applyInstalledResultFilter(invocation.method.name, result)
            else -> filterSingleResolveInfo(result)
        }
    }

    private fun shouldShortCircuitUnmatchedIntentQuery(
        delegate: VirtualPackageDelegate,
        explicitPackage: String?,
    ): Boolean {
        if (explicitPackage.isNullOrBlank()) return false
        return delegate.isHiddenPackage(explicitPackage) ||
            explicitPackage == binderContext.guestPackageName ||
            delegate.resolvePackageUid(explicitPackage) != null
    }

    private fun filterSingleResolveInfo(result: Any?): Any? {
        val delegate = virtualPackageDelegate ?: return result
        val resolvedPkg = ParceledListSliceFilter.extractPackageName(result) ?: return result
        return if (delegate.isHiddenPackage(resolvedPkg) || resolvedPkg == binderContext.hostPackageName) {
            null
        } else {
            result
        }
    }

    private fun applyInstalledResultFilter(methodName: String, result: Any?): Any? {
        val delegate = virtualPackageDelegate ?: return result
        val delegateFiltered = delegate.filterInstalledResult(methodName, result)
        return ParceledListSliceFilter.filterHidden(delegateFiltered, delegate::isHiddenPackage)
    }

    private fun extractIntArg(invocation: InvocationContext): Int? =
        invocation.firstArgOfType(Int::class.javaObjectType)
            ?: invocation.firstArgOfType(Int::class.java)

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        val atClassResult = BinderReflection.findClass(ACTIVITY_THREAD_CLASS, SERVICE_NAME)
        if (atClassResult is AppResult.Failure) return null
        val atClass = (atClassResult as AppResult.Success).data
        val updateResult = BinderReflection.setFieldValue(
            target = null,
            clazz = atClass,
            fieldName = "sPackageManager",
            value = proxyInterface,
            serviceName = SERVICE_NAME,
        )
        return (updateResult as? AppResult.Failure)?.let { failure ->
            binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "onPostInstall",
                code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                message = "ServiceManager hooked, but ActivityThread.sPackageManager update failed",
                cause = failure.error.cause,
            )
        }
    }

    companion object {
        const val SERVICE_NAME = "package"
        const val COMPONENT_ENABLED_STATE_DEFAULT = 0
        private const val STUB_CLASS = "android.content.pm.IPackageManager\$Stub"
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
        private val FILTERED_INTENT_QUERY_METHODS = setOf(
            "queryIntentActivities",
            "queryIntentServices",
            "queryIntentReceivers",
            "queryIntentContentProviders",
        )
    }
}
