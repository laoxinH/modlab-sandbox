package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.AppComponentFactory
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.xposed.DiscoveredXposedModule
import com.modlab.sandbox.engine.xposed.ModuleLoadReport

/**
 * Ordered 6-stage cold-start pipeline defined in `docs/ARCHITECTURE.md`.
 */
enum class GuestBootstrapStep {
    HIDDEN_API_EXEMPTION,
    NATIVE_IO_INIT,
    BINDER_PROXIES,
    GUEST_CLASSLOADER_AND_CONTEXT,
    XPOSED_RUNTIME,
    GUEST_APPLICATION_STARTUP,
}

data class GuestBootstrapRequest(
    val hostPackageName: String,
    val hostUid: Int = BinderContext.UNSET_UID,
    val packageRecord: VirtualPackageRecord,
    val slotIndex: Int,
    val sandboxRoot: String,
    val moduleCandidates: List<DiscoveredXposedModule> = emptyList(),
    val explicitScopes: List<ModuleScope> = emptyList(),
    val debugNativeIo: Boolean = false,
    val hostPid: Int? = null,
    val exemptIoPrefixes: Set<String> = emptySet(),
    val stealthPolicy: StealthPolicy = StealthPolicy(),
    val packageSignature: PackageSignatureSnapshot? = null,
    val hiddenPackageNames: Set<String> = emptySet(),
    val activeModulePackages: Set<String> = emptySet(),
    val hostInstalledModulePackages: Set<String> = emptySet(),
    val sandboxPackageNames: Set<String> = emptySet(),
    val targetProcessName: String = "",
    val appLabel: String = "",
    val displayAlias: String? = null,
    val iconPath: String? = null,
    val iconBadgeEnabled: Boolean = true,
    val iconBadgePosition: String = IconBadgePosition.BOTTOM_END.name,
    val realInstallSourceDir: String = "",
    val realInstallSplitDirs: List<String> = emptyList(),
    val realInstallNativeLibDir: String = "",
    val realInstallNativeLibDirSafe: Boolean? = null,
    val hostInstallSourceDir: String = "",
    val hostInstallSplitDirs: List<String> = emptyList(),
    val hostInstallNativeLibDir: String = "",
) {
    val resolvedProcessName: String
        get() = com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool.normalizeProcessName(
            packageRecord.packageName,
            targetProcessName,
        )

    /**
     * Returns true iff every guest `<service>` bound to [resolvedProcessName] declares
     * `android:isolatedProcess="true"` (matching Android's isolated UID sandbox contract).
     */
    val isIsolatedProcess: Boolean
        get() {
            val proc = resolvedProcessName
            val pkg = packageRecord.packageName
            val servicesInProcess = packageRecord.components.filter { comp ->
                comp.kind == com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind.SERVICE &&
                    com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool.normalizeProcessName(
                        pkg,
                        comp.processName,
                    ) == proc
            }
            return servicesInProcess.isNotEmpty() && servicesInProcess.all { comp ->
                (comp.flags and ServiceInfo.FLAG_ISOLATED_PROCESS) != 0
            }
        }

    fun resolvedIconBadgePolicy(): IconBadgePolicy = IconBadgePolicy(
        enabled = iconBadgeEnabled,
        position = IconBadgePosition.fromStoredName(iconBadgePosition),
    )
}

data class GuestEnvironment(
    val packageRecord: VirtualPackageRecord,
    val applicationInfo: ApplicationInfo,
    val classLoader: ClassLoader,
    val loadedApk: Any?,
    val guestContext: Context,
    val appComponentFactory: AppComponentFactory? = null,
)

data class GuestApplicationSession(val application: Application?, val installedProviderCount: Int)

data class GuestBootstrapReport(
    val packageName: String,
    val userId: Int,
    val slotIndex: Int,
    val sandboxRoot: String = "",
    val completedSteps: List<GuestBootstrapStep>,
    val nativeIoStatus: NativeIoStatus,
    val binderReport: BinderInstallReport,
    val xposedReport: ModuleLoadReport,
    val environment: GuestEnvironment,
    val applicationSession: GuestApplicationSession,
    val stealthPolicy: StealthPolicy = StealthPolicy(),
)

/** Step 1: Exempt Android 15+ hidden API restrictions. */
fun interface HiddenApiExemptionStep {
    fun exemptAll(): AppResult<Unit>
}

/** Step 2: Build path rule snapshot and activate `PltHookBackend` Native IO interception. */
fun interface NativeIoBootstrapStep {
    fun initializeAndActivate(request: GuestBootstrapRequest): AppResult<NativeIoStatus>
}

/** Step 3: Install ~15 core SystemService Binder proxies and mount `ActivityThread.mH` callback. */
fun interface BinderProxyBootstrapStep {
    fun installProxies(request: GuestBootstrapRequest): AppResult<BinderInstallReport>

    fun onGuestClassLoaderReady(classLoader: ClassLoader) = Unit
}

/** Step 4: Construct guest `LoadedApk`, `PathClassLoader`, and isolated `ContextImpl`. */
fun interface GuestEnvironmentBuilder {
    fun buildEnvironment(request: GuestBootstrapRequest): AppResult<GuestEnvironment>
}

/** Step 5: Initialize LSPlant and load scoped `libxposed API 102` modules. */
fun interface XposedBootstrapStep {
    fun initializeAndLoadModules(
        request: GuestBootstrapRequest,
        environment: GuestEnvironment,
    ): AppResult<ModuleLoadReport>
}

/** Step 6: Attach and launch guest `Application` and guest `ContentProvider`s. */
fun interface GuestApplicationLauncher {
    fun launchApplication(
        request: GuestBootstrapRequest,
        environment: GuestEnvironment,
    ): AppResult<GuestApplicationSession>
}
