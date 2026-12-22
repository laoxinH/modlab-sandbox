package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchBundle
import com.modlab.sandbox.engine.sandbox.ipc.toDomain
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.xposed.DiscoveredXposedModule
import com.modlab.sandbox.engine.xposed.XposedModuleMetadata
import com.modlab.sandbox.engine.xposed.XposedModuleMetadataParser
import java.io.File

/**
 * Converts a serialized host [GuestLaunchBundle] into a [GuestBootstrapRequest] for the 6-stage
 * guest cold-start pipeline, resolving Xposed module APK metadata and target process name.
 */
internal object GuestBootstrapBundleConverter {
    fun toBootstrapRequest(bundle: GuestLaunchBundle, packageRecord: VirtualPackageRecord): GuestBootstrapRequest {
        val metadataParser = XposedModuleMetadataParser()
        val discoveredModules = bundle.moduleCandidates.map { dto ->
            val module = dto.toDomain()
            val apkFile = File(module.apkPath)
            val metadata = (metadataParser.parseApk(apkFile, module.packageName) as? AppResult.Success)?.data
                ?: XposedModuleMetadata(
                    minApiVersion = module.apiVersion,
                    targetApiVersion = module.apiVersion,
                    staticScope = false,
                    entryClasses = emptyList(),
                    defaultScopes = emptyList(),
                )
            DiscoveredXposedModule(module = module, metadata = metadata)
        }
        return GuestBootstrapRequest(
            slotIndex = bundle.slotIndex,
            sandboxRoot = bundle.sandboxRoot,
            hostPackageName = bundle.hostPackageName,
            hostUid = bundle.hostUid,
            packageRecord = packageRecord,
            moduleCandidates = discoveredModules,
            explicitScopes = bundle.explicitScopes.map { it.toDomain() },
            debugNativeIo = bundle.debugLogging,
            exemptIoPrefixes = bundle.exemptIoPrefixes.toSet(),
            stealthPolicy = bundle.stealthPolicy.toDomain(),
            packageSignature = bundle.packageSignature?.toDomain(),
            hiddenPackageNames = bundle.hiddenPackageNames.toSet(),
            activeModulePackages = bundle.activeModulePackages.toSet(),
            hostInstalledModulePackages = bundle.hostInstalledModulePackages.toSet(),
            sandboxPackageNames = bundle.sandboxPackageNames.toSet(),
            targetProcessName = bundle.resolvedProcessName(),
            appLabel = bundle.appLabel.ifBlank { packageRecord.label },
            displayAlias = bundle.displayAlias,
            iconPath = bundle.iconPath,
            iconBadgeEnabled = bundle.iconBadgeEnabled,
            iconBadgePosition = bundle.iconBadgePosition,
            realInstallSourceDir = bundle.realInstallSourceDir,
            realInstallSplitDirs = bundle.realInstallSplitDirs,
            realInstallNativeLibDir = bundle.realInstallNativeLibDir,
            realInstallNativeLibDirSafe = bundle.realInstallNativeLibDirSafe,
            hostInstallSourceDir = bundle.hostInstallSourceDir,
            hostInstallSplitDirs = bundle.hostInstallSplitDirs,
            hostInstallNativeLibDir = bundle.hostInstallNativeLibDir,
        )
    }
}
