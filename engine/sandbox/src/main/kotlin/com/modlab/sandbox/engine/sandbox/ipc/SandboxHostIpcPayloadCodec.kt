package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import kotlinx.serialization.json.Json

internal data class ResolvedLaunchModuleContext(
    val modules: List<XposedModule>,
    val stealthPolicy: StealthPolicy,
    val hiddenPackages: List<String>,
    val explicitScopes: List<ModuleScope>,
    val hostModulePackages: Set<String>,
)

/**
 * Structured JSON decoder and launch-context policy helper for [SandboxHostIpcBridge].
 */
internal object SandboxHostIpcPayloadCodec {
    inline fun <reified T> decode(json: Json, raw: String, methodName: String): AppResult<T> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = "SandboxIpcProvider",
                methodName = methodName,
                code = SandboxHostIpcBridge.CODE_IPC_PAYLOAD_INVALID,
                message = "Invalid IPC JSON payload for $methodName: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        json.decodeFromString<T>(raw)
    }

    suspend fun resolveLaunchModuleContext(
        targetPackageName: String,
        allModules: List<XposedModule>,
        filterEnabledModules: suspend () -> List<XposedModule>,
        loadStealthPolicy: suspend () -> StealthPolicy,
        loadExplicitScopes: suspend () -> List<ModuleScope>,
    ): ResolvedLaunchModuleContext {
        val isKnownXposedModule = allModules.any { it.packageName == targetPackageName }
        val hostModulePackages = allModules
            .filter { it.source == ModuleSource.HOST_INSTALLED && !it.isSandboxSameUidHosted }
            .mapTo(linkedSetOf()) { it.packageName }
        val modules = if (isKnownXposedModule) emptyList() else filterEnabledModules()
        val stealthPolicy = if (isKnownXposedModule) StealthPolicy.DISABLED else loadStealthPolicy()
        val hiddenPackages = if (stealthPolicy.isPackageHidingActive) {
            allModules.map { it.packageName }.distinct().sorted()
        } else {
            emptyList()
        }
        val explicitScopes = if (isKnownXposedModule) emptyList() else loadExplicitScopes()
        return ResolvedLaunchModuleContext(
            modules = modules,
            stealthPolicy = stealthPolicy,
            hiddenPackages = hiddenPackages,
            explicitScopes = explicitScopes,
            hostModulePackages = hostModulePackages,
        )
    }

    @Suppress("LongParameterList")
    fun assembleLaunchBundle(
        slotIndex: Int,
        sandboxRoot: String,
        hostPackageName: String,
        hostUid: Int,
        pkgRecord: VirtualPackageRecord,
        launchCtx: ResolvedLaunchModuleContext,
        exemptIoPrefixes: List<String>,
        effectiveDebug: Boolean,
        packageSignature: PackageSignatureSnapshot?,
        sandboxPackages: List<String>,
        resolvedProcess: String,
        persistedApp: VirtualApp?,
        iconPath: String?,
        badgePolicy: IconBadgePolicy,
        realPaths: RealInstallPaths?,
        hostPaths: RealInstallPaths?,
    ): GuestLaunchBundle = GuestLaunchBundle(
        slotIndex = slotIndex,
        sandboxRoot = sandboxRoot,
        hostPackageName = hostPackageName,
        hostUid = hostUid,
        packageRecord = pkgRecord.toDto(),
        moduleCandidates = launchCtx.modules.map { it.toDto() },
        explicitScopes = launchCtx.explicitScopes.map { it.toDto() },
        exemptIoPrefixes = exemptIoPrefixes,
        debugLogging = effectiveDebug,
        stealthPolicy = launchCtx.stealthPolicy.toDto(),
        packageSignature = packageSignature?.toDto(),
        hiddenPackageNames = launchCtx.hiddenPackages,
        activeModulePackages = launchCtx.modules.map { it.packageName }.distinct().sorted(),
        hostInstalledModulePackages = launchCtx.hostModulePackages.sorted(),
        sandboxPackageNames = sandboxPackages,
        targetProcessName = resolvedProcess,
        appLabel = persistedApp?.label?.takeIf { it.isNotBlank() } ?: pkgRecord.label,
        displayAlias = persistedApp?.displayAlias,
        iconPath = iconPath,
        iconBadgeEnabled = badgePolicy.enabled,
        iconBadgePosition = badgePolicy.position.name,
        realInstallSourceDir = realPaths?.sourceDir.orEmpty(),
        realInstallSplitDirs = realPaths?.splitSourceDirs.orEmpty(),
        realInstallNativeLibDir = realPaths?.nativeLibraryDir.orEmpty(),
        realInstallNativeLibDirSafe = realPaths?.nativeLibraryDir?.let(NativeLibExtractor::isSafeRealNativeLibDir),
        hostInstallSourceDir = hostPaths?.sourceDir.orEmpty(),
        hostInstallSplitDirs = hostPaths?.splitSourceDirs.orEmpty(),
        hostInstallNativeLibDir = hostPaths?.nativeLibraryDir.orEmpty(),
    )
}
