package com.modlab.sandbox.engine.sandbox.pkg

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.binder.proxies.VirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout

/**
 * Bridges [VirtualPackageStore] and [VirtualComponentResolver] into `engine:binder`'s [VirtualPackageDelegate].
 */
class SandboxVirtualPackageDelegate(
    private val packageStore: VirtualPackageStore,
    private val resolver: VirtualComponentResolver,
    private val pathLayout: SandboxPathLayout? = null,
    private val userId: Int = VirtualApp.DEFAULT_USER_ID,
    private val hostUid: Int = 0,
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
) : VirtualPackageDelegate {
    override fun resolvePackageQuery(methodName: String, packageName: String, args: Array<Any?>): Any? {
        val record = packageStore.get(packageName, userId) ?: return null
        return when (methodName) {
            "getApplicationInfo" -> toApplicationInfo(record)
            "getPackageInfo", "getPackageInfoVersioned" -> toPackageInfo(record)
            "getInstallerPackageName" -> "com.modlab.sandbox"
            else -> null
        }
    }

    override fun resolveComponentQuery(methodName: String, component: ComponentName, args: Array<Any?>): Any? {
        val record = packageStore.get(component.packageName, userId)
        val kind = methodToComponentKind(methodName)
        val comp = if (record != null && kind != null) {
            resolver.resolveComponent(component.packageName, component.className, kind, userId)
        } else {
            null
        }
        return if (record == null || kind == null || comp == null) {
            null
        } else {
            val appInfo = toApplicationInfo(record)
            when (kind) {
                VirtualComponentKind.ACTIVITY, VirtualComponentKind.RECEIVER -> toActivityInfo(comp, appInfo)
                VirtualComponentKind.SERVICE -> toServiceInfo(comp, appInfo)
                VirtualComponentKind.PROVIDER -> toProviderInfo(comp, appInfo)
            }
        }
    }

    override fun resolveIntentQuery(methodName: String, intent: Intent, args: Array<Any?>): Any? {
        val kind = intentMethodToKind(methodName) ?: return null
        val component = intent.component
        val query = VirtualIntentQuery(
            action = intent.action,
            categories = intent.categories?.toSet().orEmpty(),
            packageName = component?.packageName ?: intent.`package`,
            className = component?.className,
            scheme = intent.scheme,
            mimeType = intent.type,
        )
        val first = resolver.resolveByQuery(query, kind, userId).firstOrNull()
        val pkg = first?.let { packageStore.get(it.packageName, userId) }
        val isSingleResolve = methodName == "resolveIntent" || methodName == "resolveService"
        return if (isSingleResolve && first != null && pkg != null) {
            toResolveInfo(first, toApplicationInfo(pkg))
        } else {
            null
        }
    }

    fun toApplicationInfo(record: VirtualPackageRecord): ApplicationInfo = ApplicationInfo().apply {
        packageName = record.packageName
        processName = record.packageName
        className = record.applicationClassName
        appComponentFactory = record.appComponentFactory
        sourceDir = record.baseApkPath
        publicSourceDir = record.baseApkPath
        if (record.splitApkPaths.isNotEmpty()) {
            splitSourceDirs = record.splitApkPaths.toTypedArray()
            splitPublicSourceDirs = record.splitApkPaths.toTypedArray()
        }
        nativeLibraryDir = record.nativeLibDir
        dataDir = pathLayout?.dataDir(record.userId, record.packageName) ?: record.nativeLibDir
        deviceProtectedDataDir = pathLayout?.deDataDir(record.userId, record.packageName) ?: dataDir
        assignCredentialProtectedDataDir(this, dataDir)
        targetSdkVersion = record.targetSdkVersion
        minSdkVersion = record.minSdkVersion
        theme = record.theme
        flags = record.flags
        icon = record.icon
        labelRes = record.labelRes
        metaData = record.metaData.toAndroidBundle()
        if (hostUid > 0) {
            uid = hostUid
        }
        enabled = true
    }

    fun toPackageInfo(record: VirtualPackageRecord): PackageInfo = PackageInfo().apply {
        val appInfo = toApplicationInfo(record)
        packageName = record.packageName
        versionName = record.versionName
        longVersionCode = record.versionCode
        applicationInfo = appInfo
        activities = record.components
            .filter { it.kind == VirtualComponentKind.ACTIVITY }
            .map { toActivityInfo(it, appInfo) }
            .toTypedArray()
        services = record.components
            .filter { it.kind == VirtualComponentKind.SERVICE }
            .map { toServiceInfo(it, appInfo) }
            .toTypedArray()
        receivers = record.components
            .filter { it.kind == VirtualComponentKind.RECEIVER }
            .map { toActivityInfo(it, appInfo) }
            .toTypedArray()
        providers = record.components
            .filter { it.kind == VirtualComponentKind.PROVIDER }
            .map { toProviderInfo(it, appInfo) }
            .toTypedArray()
    }

    @SuppressLint("WrongConstant")
    fun toActivityInfo(component: VirtualComponentRecord, appInfo: ApplicationInfo): ActivityInfo =
        ActivityInfo().apply {
            packageName = component.packageName
            name = component.className
            processName = component.processName
            exported = component.exported
            permission = component.permission
            theme = component.theme
            flags = component.flags
            launchMode = component.launchMode
            configChanges = component.configChanges
            softInputMode = component.softInputMode
            screenOrientation = component.screenOrientation
            taskAffinity = component.taskAffinity
            icon = component.icon
            labelRes = component.labelRes
            metaData = component.metaData.toAndroidBundle()
            applicationInfo = appInfo
            enabled = true
        }

    fun toServiceInfo(component: VirtualComponentRecord, appInfo: ApplicationInfo): ServiceInfo = ServiceInfo().apply {
        packageName = component.packageName
        name = component.className
        processName = component.processName
        exported = component.exported
        permission = component.permission
        flags = component.flags
        icon = component.icon
        labelRes = component.labelRes
        metaData = component.metaData.toAndroidBundle()
        applicationInfo = appInfo
        enabled = true
    }

    fun toProviderInfo(component: VirtualComponentRecord, appInfo: ApplicationInfo): ProviderInfo =
        ProviderInfo().apply {
            packageName = component.packageName
            name = component.className
            processName = component.processName
            exported = component.exported
            authority = component.authorities.joinToString(separator = ";")
            flags = component.flags
            icon = component.icon
            labelRes = component.labelRes
            grantUriPermissions = component.grantUriPermissions
            initOrder = component.initOrder
            multiprocess = component.multiprocess
            metaData = component.metaData.toAndroidBundle()
            applicationInfo = appInfo
            enabled = true
        }

    private fun List<VirtualMetaEntry>.toAndroidBundle(): Bundle? {
        if (isEmpty()) return null
        val bundle = Bundle()
        for (entry in this) {
            when (entry.type) {
                VirtualMetaEntry.TYPE_STRING -> bundle.putString(entry.key, entry.value)
                VirtualMetaEntry.TYPE_INT -> entry.value.toIntOrNull()?.let { bundle.putInt(entry.key, it) }
                VirtualMetaEntry.TYPE_BOOLEAN -> bundle.putBoolean(entry.key, entry.value.toBoolean())
                VirtualMetaEntry.TYPE_FLOAT -> entry.value.toFloatOrNull()?.let { bundle.putFloat(entry.key, it) }
                VirtualMetaEntry.TYPE_LONG -> entry.value.toLongOrNull()?.let { bundle.putLong(entry.key, it) }
            }
        }
        return bundle
    }

    private fun toResolveInfo(component: VirtualComponentRecord, appInfo: ApplicationInfo): ResolveInfo =
        ResolveInfo().apply {
            when (component.kind) {
                VirtualComponentKind.ACTIVITY, VirtualComponentKind.RECEIVER ->
                    activityInfo = toActivityInfo(component, appInfo)

                VirtualComponentKind.SERVICE -> serviceInfo = toServiceInfo(component, appInfo)

                VirtualComponentKind.PROVIDER -> providerInfo = toProviderInfo(component, appInfo)
            }
        }

    private fun assignCredentialProtectedDataDir(appInfo: ApplicationInfo, resolvedDataDir: String?) {
        if (resolvedDataDir.isNullOrBlank()) return
        val field =
            (reflector.findField(ApplicationInfo::class.java, "credentialProtectedDataDir") as? AppResult.Success)
                ?.data ?: return
        reflector.setFieldValue(field, appInfo, resolvedDataDir)
    }

    private fun methodToComponentKind(methodName: String): VirtualComponentKind? = when (methodName) {
        "getActivityInfo" -> VirtualComponentKind.ACTIVITY
        "getServiceInfo" -> VirtualComponentKind.SERVICE
        "getReceiverInfo" -> VirtualComponentKind.RECEIVER
        "getProviderInfo" -> VirtualComponentKind.PROVIDER
        else -> null
    }

    private fun intentMethodToKind(methodName: String): VirtualComponentKind? = when (methodName) {
        "resolveIntent", "queryIntentActivities" -> VirtualComponentKind.ACTIVITY
        "resolveService", "queryIntentServices" -> VirtualComponentKind.SERVICE
        "queryIntentReceivers" -> VirtualComponentKind.RECEIVER
        "queryIntentContentProviders" -> VirtualComponentKind.PROVIDER
        else -> null
    }
}
