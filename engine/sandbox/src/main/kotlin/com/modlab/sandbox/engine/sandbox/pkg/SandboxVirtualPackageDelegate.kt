package com.modlab.sandbox.engine.sandbox.pkg

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.binder.proxies.VirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.stealth.signature.SigningInfoBuilder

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
    stealthPolicy: StealthPolicy = StealthPolicy(),
    packageSignature: PackageSignatureSnapshot? = null,
    hiddenPackageNames: Set<String> = emptySet(),
    hostPackageName: String = SandboxStealthPackageHelper.DEFAULT_HOST_PACKAGE,
    private val activeGuestPackageName: String? = null,
    signingInfoBuilder: SigningInfoBuilder = SigningInfoBuilder(reflector),
    installSourceInfoFactory: ((String) -> Any?)? = null,
    private val bundleFactory: () -> Bundle = ::Bundle,
) : VirtualPackageDelegate {
    private val stealthHelper = SandboxStealthPackageHelper(
        stealthPolicy = stealthPolicy,
        packageSignature = packageSignature,
        hiddenPackageNames = hiddenPackageNames,
        hostPackageName = hostPackageName,
        activeGuestPackageName = activeGuestPackageName,
        reflector = reflector,
        signingInfoBuilder = signingInfoBuilder,
        installSourceInfoFactory = installSourceInfoFactory,
    )

    override fun isHiddenPackage(packageName: String): Boolean = stealthHelper.isHiddenPackage(packageName)

    override fun resolveHasSigningCertificate(packageName: String, certificate: ByteArray, type: Int): Boolean? =
        stealthHelper.resolveHasSigningCertificate(packageName, certificate, type)

    override fun resolveInstallSourceInfo(packageName: String): Any? {
        val isVirtual = packageStore.get(packageName, userId) != null || activeGuestPackageName == packageName
        return if (isVirtual) stealthHelper.buildInstallSourceInfo() else null
    }

    override fun resolvePackagesForUid(uid: Int): Array<String>? = stealthHelper.resolvePackagesForUid(
        uid = uid,
        hostUid = hostUid,
        virtualPackages = packageStore.listPackages(userId).map { it.packageName },
    )

    override fun filterInstalledResult(methodName: String, result: Any?): Any? =
        stealthHelper.filterInstalledResult(result)

    override fun resolvePackageQuery(methodName: String, packageName: String, args: Array<Any?>): Any? {
        val record = packageStore.get(packageName, userId) ?: return null
        val includeMetaData = hasMetaDataFlag(args)
        return when (methodName) {
            "getApplicationInfo" -> toApplicationInfo(record, includeMetaData = includeMetaData)
            "getPackageInfo", "getPackageInfoVersioned" -> toPackageInfo(record, includeMetaData = includeMetaData)
            "getInstallerPackageName" -> stealthHelper.resolveInstallerPackage()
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
            val includeMetaData = hasMetaDataFlag(args)
            val appInfo = toApplicationInfo(record, includeMetaData = includeMetaData)
            when (kind) {
                VirtualComponentKind.ACTIVITY, VirtualComponentKind.RECEIVER ->
                    toActivityInfo(comp, appInfo, includeMetaData = includeMetaData)

                VirtualComponentKind.SERVICE -> toServiceInfo(comp, appInfo, includeMetaData = includeMetaData)

                VirtualComponentKind.PROVIDER -> toProviderInfo(comp, appInfo, includeMetaData = includeMetaData)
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
            val includeMetaData = hasMetaDataFlag(args)
            toResolveInfo(
                first,
                toApplicationInfo(pkg, includeMetaData = includeMetaData),
                includeMetaData = includeMetaData,
            )
        } else {
            null
        }
    }

    fun toApplicationInfo(record: VirtualPackageRecord, includeMetaData: Boolean = false): ApplicationInfo =
        ApplicationInfo().apply {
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
            metaData = if (includeMetaData) record.metaData.toAndroidBundle() else null
            if (hostUid > 0) {
                uid = hostUid
            }
            enabled = true
            stealthHelper.applyVirtualCodePaths(this, record)
        }

    fun toPackageInfo(record: VirtualPackageRecord, includeMetaData: Boolean = false): PackageInfo =
        PackageInfo().apply {
            val appInfo = toApplicationInfo(record, includeMetaData = includeMetaData)
            packageName = record.packageName
            versionName = record.versionName
            longVersionCode = record.versionCode
            applicationInfo = appInfo
            activities = record.components
                .filter { it.kind == VirtualComponentKind.ACTIVITY }
                .map { toActivityInfo(it, appInfo, includeMetaData = includeMetaData) }
                .toTypedArray()
            services = record.components
                .filter { it.kind == VirtualComponentKind.SERVICE }
                .map { toServiceInfo(it, appInfo, includeMetaData = includeMetaData) }
                .toTypedArray()
            receivers = record.components
                .filter { it.kind == VirtualComponentKind.RECEIVER }
                .map { toActivityInfo(it, appInfo, includeMetaData = includeMetaData) }
                .toTypedArray()
            providers = record.components
                .filter { it.kind == VirtualComponentKind.PROVIDER }
                .map { toProviderInfo(it, appInfo, includeMetaData = includeMetaData) }
                .toTypedArray()
            stealthHelper.applySignatureSpoofing(this, record)
        }

    @SuppressLint("WrongConstant")
    fun toActivityInfo(
        component: VirtualComponentRecord,
        appInfo: ApplicationInfo,
        includeMetaData: Boolean = false,
    ): ActivityInfo = ActivityInfo().apply {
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
        metaData = if (includeMetaData) component.metaData.toAndroidBundle() else null
        applicationInfo = appInfo
        enabled = true
    }

    fun toServiceInfo(
        component: VirtualComponentRecord,
        appInfo: ApplicationInfo,
        includeMetaData: Boolean = false,
    ): ServiceInfo = ServiceInfo().apply {
        packageName = component.packageName
        name = component.className
        processName = component.processName
        exported = component.exported
        permission = component.permission
        flags = component.flags
        icon = component.icon
        labelRes = component.labelRes
        metaData = if (includeMetaData) component.metaData.toAndroidBundle() else null
        applicationInfo = appInfo
        enabled = true
    }

    fun toProviderInfo(
        component: VirtualComponentRecord,
        appInfo: ApplicationInfo,
        includeMetaData: Boolean = false,
    ): ProviderInfo = ProviderInfo().apply {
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
        metaData = if (includeMetaData) component.metaData.toAndroidBundle() else null
        applicationInfo = appInfo
        enabled = true
    }

    private fun hasMetaDataFlag(args: Array<Any?>): Boolean =
        (extractQueryFlags(args) and PackageManager.GET_META_DATA.toLong()) != 0L

    private fun extractQueryFlags(args: Array<Any?>): Long {
        val longFlags = args.firstOrNull { it is Long } as? Long
        return longFlags ?: (args.firstOrNull { it is Int } as? Int)?.toLong() ?: 0L
    }

    private fun List<VirtualMetaEntry>.toAndroidBundle(): Bundle? {
        if (isEmpty()) return null
        val bundle = bundleFactory()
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

    private fun toResolveInfo(
        component: VirtualComponentRecord,
        appInfo: ApplicationInfo,
        includeMetaData: Boolean = false,
    ): ResolveInfo = ResolveInfo().apply {
        when (component.kind) {
            VirtualComponentKind.ACTIVITY, VirtualComponentKind.RECEIVER ->
                activityInfo = toActivityInfo(component, appInfo, includeMetaData = includeMetaData)

            VirtualComponentKind.SERVICE ->
                serviceInfo = toServiceInfo(component, appInfo, includeMetaData = includeMetaData)

            VirtualComponentKind.PROVIDER ->
                providerInfo = toProviderInfo(component, appInfo, includeMetaData = includeMetaData)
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
