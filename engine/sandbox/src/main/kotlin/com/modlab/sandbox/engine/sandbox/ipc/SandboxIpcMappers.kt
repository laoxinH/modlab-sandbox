package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualMetaEntry
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord

fun VirtualPackageRecord.toDto(): VirtualPackageDto = VirtualPackageDto(
    packageName = packageName,
    label = label,
    versionName = versionName,
    versionCode = versionCode,
    userId = userId,
    baseApkPath = baseApkPath,
    splitApkPaths = splitApkPaths,
    nativeLibDir = nativeLibDir,
    applicationClassName = applicationClassName,
    appComponentFactory = appComponentFactory,
    targetSdkVersion = targetSdkVersion,
    minSdkVersion = minSdkVersion,
    theme = theme,
    flags = flags,
    icon = icon,
    labelRes = labelRes,
    metaData = metaData.map { it.toDto() },
    requestedPermissions = requestedPermissions,
    components = components.map { it.toDto() },
)

fun VirtualPackageDto.toDomain(): VirtualPackageRecord = VirtualPackageRecord(
    packageName = packageName,
    label = label,
    versionName = versionName,
    versionCode = versionCode,
    userId = userId,
    baseApkPath = baseApkPath,
    splitApkPaths = splitApkPaths,
    nativeLibDir = nativeLibDir,
    applicationClassName = applicationClassName,
    appComponentFactory = appComponentFactory,
    targetSdkVersion = targetSdkVersion,
    minSdkVersion = minSdkVersion,
    theme = theme,
    flags = flags,
    icon = icon,
    labelRes = labelRes,
    metaData = metaData.map { it.toDomain() },
    requestedPermissions = requestedPermissions,
    components = components.map { it.toDomain() },
)

private fun VirtualComponentRecord.toDto(): VirtualComponentDto = VirtualComponentDto(
    packageName = packageName,
    className = className,
    kind = kind.name,
    processName = processName,
    exported = exported,
    permission = permission,
    authorities = authorities,
    intentFilters = intentFilters.map { f ->
        IntentFilterDto(
            actions = f.actions.toList(),
            categories = f.categories.toList(),
            schemes = f.schemes.toList(),
            mimeTypes = f.mimeTypes.toList(),
            authorities = f.authorities.toList(),
        )
    },
    theme = theme,
    flags = flags,
    launchMode = launchMode,
    configChanges = configChanges,
    softInputMode = softInputMode,
    screenOrientation = screenOrientation,
    taskAffinity = taskAffinity,
    icon = icon,
    labelRes = labelRes,
    grantUriPermissions = grantUriPermissions,
    initOrder = initOrder,
    multiprocess = multiprocess,
    isTranslucent = isTranslucent,
    enabled = enabled,
    metaData = metaData.map { it.toDto() },
)

private fun VirtualComponentDto.toDomain(): VirtualComponentRecord = VirtualComponentRecord(
    packageName = packageName,
    className = className,
    kind = VirtualComponentKind.entries.firstOrNull { it.name == kind } ?: VirtualComponentKind.ACTIVITY,
    processName = processName,
    exported = exported,
    permission = permission,
    authorities = authorities,
    intentFilters = intentFilters.map { f ->
        VirtualIntentFilter(
            actions = f.actions.toSet(),
            categories = f.categories.toSet(),
            schemes = f.schemes.toSet(),
            mimeTypes = f.mimeTypes.toSet(),
            authorities = f.authorities.toSet(),
        )
    },
    theme = theme,
    flags = flags,
    launchMode = launchMode,
    configChanges = configChanges,
    softInputMode = softInputMode,
    screenOrientation = screenOrientation,
    taskAffinity = taskAffinity,
    icon = icon,
    labelRes = labelRes,
    grantUriPermissions = grantUriPermissions,
    initOrder = initOrder,
    multiprocess = multiprocess,
    isTranslucent = isTranslucent,
    enabled = enabled,
    metaData = metaData.map { it.toDomain() },
)

private fun VirtualMetaEntry.toDto(): VirtualMetaEntryDto = VirtualMetaEntryDto(
    key = key,
    type = type,
    value = value,
)

private fun VirtualMetaEntryDto.toDomain(): VirtualMetaEntry = VirtualMetaEntry(
    key = key,
    type = type,
    value = value,
)

fun XposedModule.toDto(): XposedModuleDto = XposedModuleDto(
    packageName = packageName,
    name = name,
    versionName = versionName,
    apiVersion = apiVersion,
    source = source.name,
    apkPath = apkPath,
    isEnabled = isEnabled,
    defaultScopes = defaultScopes,
    staticScope = staticScope,
    settingsActivityClassName = settingsActivityClassName,
    hasXposedServiceProvider = hasXposedServiceProvider,
    hostingMode = hostingMode.name,
    advertiseSystemCapCompat = advertiseSystemCapCompat,
    hasCustomContentProvider = hasCustomContentProvider,
)

fun XposedModuleDto.toDomain(): XposedModule = XposedModule(
    packageName = packageName,
    name = name,
    versionName = versionName,
    apiVersion = apiVersion,
    source = ModuleSource.entries.firstOrNull { it.name == source } ?: ModuleSource.LOCAL_IMPORTED,
    apkPath = apkPath,
    isEnabled = isEnabled,
    defaultScopes = defaultScopes,
    staticScope = staticScope,
    settingsActivityClassName = settingsActivityClassName,
    hasXposedServiceProvider = hasXposedServiceProvider,
    hostingMode = com.modlab.sandbox.core.model.ModuleHostingMode.entries.firstOrNull { it.name == hostingMode }
        ?: com.modlab.sandbox.core.model.ModuleHostingMode.HOST_DIRECT,
    advertiseSystemCapCompat = advertiseSystemCapCompat,
    hasCustomContentProvider = hasCustomContentProvider,
)

fun ModuleScope.toDto(): ModuleScopeDto = ModuleScopeDto(
    modulePackageName = modulePackageName,
    targetPackageName = targetPackageName,
    userId = userId,
)

fun ModuleScopeDto.toDomain(): ModuleScope = ModuleScope(
    modulePackageName = modulePackageName,
    targetPackageName = targetPackageName,
    userId = userId,
)

fun StealthPolicy.toDto(): StealthPolicyDto = StealthPolicyDto(
    enabled = enabled,
    hideProcMapsAndMountInfo = hideProcMapsAndMountInfo,
    spoofOriginalSignature = spoofOriginalSignature,
    hideHostAndXposedPackages = hideHostAndXposedPackages,
    spoofProcessAndCodePath = spoofProcessAndCodePath,
    lazyLoadXposedRuntime = lazyLoadXposedRuntime,
    interceptRawSyscall = interceptRawSyscall,
    spoofedInstallerPackage = spoofedInstallerPackage,
)

fun StealthPolicyDto.toDomain(): StealthPolicy = StealthPolicy(
    enabled = enabled,
    hideProcMapsAndMountInfo = hideProcMapsAndMountInfo,
    spoofOriginalSignature = spoofOriginalSignature,
    hideHostAndXposedPackages = hideHostAndXposedPackages,
    spoofProcessAndCodePath = spoofProcessAndCodePath,
    lazyLoadXposedRuntime = lazyLoadXposedRuntime,
    interceptRawSyscall = interceptRawSyscall,
    spoofedInstallerPackage = spoofedInstallerPackage,
)

fun PackageSignatureSnapshot.toDto(): PackageSignatureDto = PackageSignatureDto(
    packageName = packageName,
    versionCode = versionCode,
    signerCertsBase64 = signerCertsBase64,
    pastSignerCertsBase64 = pastSignerCertsBase64,
    hasMultipleSigners = hasMultipleSigners,
)

fun PackageSignatureDto.toDomain(): PackageSignatureSnapshot = PackageSignatureSnapshot(
    packageName = packageName,
    versionCode = versionCode,
    signerCertsBase64 = signerCertsBase64,
    pastSignerCertsBase64 = pastSignerCertsBase64,
    hasMultipleSigners = hasMultipleSigners,
)
