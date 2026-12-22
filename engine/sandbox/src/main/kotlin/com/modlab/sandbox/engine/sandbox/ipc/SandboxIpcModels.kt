package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.sandbox.process.isValidIsolatedSlotIndex
import kotlinx.serialization.Serializable

/**
 * Classifies the runtime role of the current process inside ModLab Sandbox.
 */
sealed interface ProcessRole {
    data object HostMain : ProcessRole

    data class GuestSlot(val slotIndex: Int) : ProcessRole

    data class IsolatedSlot(val slotIndex: Int) : ProcessRole

    data class Auxiliary(val processName: String) : ProcessRole

    companion object {
        fun resolve(processName: String?, hostPackageName: String): ProcessRole = when {
            processName.isNullOrBlank() || processName == hostPackageName -> HostMain

            processName.startsWith("$hostPackageName:p") -> {
                val parsed = processName.removePrefix("$hostPackageName:p").toIntOrNull()
                if (parsed != null && StubComponentNames.isValidSlotIndex(parsed)) {
                    GuestSlot(parsed)
                } else {
                    Auxiliary(processName)
                }
            }

            processName.startsWith("$hostPackageName:iso") -> {
                val suffix = processName.removePrefix("$hostPackageName:iso").substringBefore(':')
                val parsed = suffix.toIntOrNull()
                if (parsed != null && StubComponentNames.isValidIsolatedSlotIndex(parsed)) {
                    IsolatedSlot(parsed)
                } else {
                    Auxiliary(processName)
                }
            }

            else -> Auxiliary(processName)
        }
    }
}

object SandboxIpcContract {
    const val AUTHORITY_SUFFIX = ".sandbox.ipc"
    const val METHOD_FETCH_LAUNCH_CONFIG = "fetch_launch_config"
    const val METHOD_REPORT_SLOT_HEARTBEAT = "report_slot_heartbeat"
    const val METHOD_REPORT_SLOT_EXITED = "report_slot_exited"
    const val METHOD_REPORT_TELEMETRY = "report_telemetry"
    const val METHOD_REPORT_CRASH_LOOP = "report_crash_loop"
    const val METHOD_REPORT_XPOSED_LOGS = "report_xposed_logs"
    const val METHOD_RESOLVE_COMPONENT_SLOT = "resolve_component_slot"
    const val METHOD_REPORT_LAUNCH_STAGE = "report_launch_stage"
    const val METHOD_GET_XPOSED_SERVICE_BINDER = "get_xposed_service_binder"
    const val METHOD_RESOLVE_PROVIDER_AUTHORITY = "resolve_provider_authority"
    const val METHOD_FETCH_VIRTUAL_PACKAGE = "fetch_virtual_package"

    const val KEY_PACKAGE_NAME = "package_name"
    const val KEY_PROCESS_NAME = "process_name"
    const val KEY_ISOLATED_PROCESS = "isolated_process"
    const val KEY_AUTHORITY = "authority"
    const val KEY_USER_ID = "user_id"
    const val KEY_SLOT_INDEX = "slot_index"
    const val KEY_LAUNCH_STAGE = "launch_stage"
    const val KEY_STUB_AUTHORITY = "stub_authority"
    const val KEY_PROCESS_TOKEN = "process_token"
    const val KEY_SERVICE_BINDER = "service_binder"
    const val KEY_PAYLOAD_JSON = "payload_json"
    const val KEY_PAYLOAD_SHMEM = "payload_shmem"
    const val KEY_PAYLOAD_SIZE_BYTES = "payload_size_bytes"
    const val KEY_OK = "ok"
    const val KEY_ERROR_CODE = "error_code"
    const val KEY_ERROR_MESSAGE = "error_message"

    fun authority(hostPackageName: String): String = "$hostPackageName$AUTHORITY_SUFFIX"
}

@Serializable
data class VirtualMetaEntryDto(val key: String, val type: String, val value: String)

@Serializable
data class IntentFilterDto(
    val actions: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val schemes: List<String> = emptyList(),
    val mimeTypes: List<String> = emptyList(),
    val authorities: List<String> = emptyList(),
)

@Serializable
data class VirtualComponentDto(
    val packageName: String,
    val className: String,
    val kind: String,
    val processName: String,
    val exported: Boolean = false,
    val permission: String? = null,
    val authorities: List<String> = emptyList(),
    val intentFilters: List<IntentFilterDto> = emptyList(),
    val theme: Int = 0,
    val flags: Int = 0,
    val launchMode: Int = 0,
    val configChanges: Int = 0,
    val softInputMode: Int = 0,
    val screenOrientation: Int = VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
    val taskAffinity: String? = null,
    val icon: Int = 0,
    val labelRes: Int = 0,
    val grantUriPermissions: Boolean = false,
    val initOrder: Int = 0,
    val multiprocess: Boolean = false,
    val isTranslucent: Boolean = false,
    val enabled: Boolean = true,
    val metaData: List<VirtualMetaEntryDto> = emptyList(),
)

@Serializable
data class VirtualPackageDto(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val baseApkPath: String,
    val splitApkPaths: List<String> = emptyList(),
    val nativeLibDir: String,
    val applicationClassName: String? = null,
    val appComponentFactory: String? = null,
    val targetSdkVersion: Int = VirtualPackageRecord.DEFAULT_TARGET_SDK,
    val minSdkVersion: Int = VirtualPackageRecord.DEFAULT_MIN_SDK,
    val theme: Int = 0,
    val flags: Int = 0,
    val icon: Int = 0,
    val labelRes: Int = 0,
    val metaData: List<VirtualMetaEntryDto> = emptyList(),
    val requestedPermissions: List<String> = emptyList(),
    val components: List<VirtualComponentDto> = emptyList(),
)

@Serializable
data class XposedModuleDto(
    val packageName: String,
    val name: String,
    val versionName: String,
    val apiVersion: Int,
    val source: String,
    val apkPath: String,
    val isEnabled: Boolean,
    val defaultScopes: List<String> = emptyList(),
    val staticScope: Boolean = false,
    val settingsActivityClassName: String? = null,
    val hasXposedServiceProvider: Boolean = false,
    val hostingMode: String = com.modlab.sandbox.core.model.ModuleHostingMode.HOST_DIRECT.name,
    val advertiseSystemCapCompat: Boolean = false,
    val hasCustomContentProvider: Boolean = false,
)

@Serializable
data class ModuleScopeDto(
    val modulePackageName: String,
    val targetPackageName: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
)

@Serializable
data class StealthPolicyDto(
    val enabled: Boolean = false,
    val hideProcMapsAndMountInfo: Boolean = true,
    val spoofOriginalSignature: Boolean = true,
    val hideHostAndXposedPackages: Boolean = true,
    val spoofProcessAndCodePath: Boolean = true,
    val lazyLoadXposedRuntime: Boolean = true,
    val interceptRawSyscall: Boolean = false,
    val spoofedInstallerPackage: String = StealthPolicy.DEFAULT_INSTALLER_PACKAGE,
)

@Serializable
data class PackageSignatureDto(
    val packageName: String,
    val versionCode: Long,
    val signerCertsBase64: List<String> = emptyList(),
    val pastSignerCertsBase64: List<String> = emptyList(),
    val hasMultipleSigners: Boolean = false,
)

@Serializable
data class GuestLaunchBundle(
    val slotIndex: Int,
    val sandboxRoot: String,
    val hostPackageName: String,
    val hostUid: Int,
    val packageRecord: VirtualPackageDto,
    val moduleCandidates: List<XposedModuleDto> = emptyList(),
    val explicitScopes: List<ModuleScopeDto> = emptyList(),
    val exemptIoPrefixes: List<String> = emptyList(),
    val debugLogging: Boolean = false,
    val stealthPolicy: StealthPolicyDto = StealthPolicyDto(),
    val packageSignature: PackageSignatureDto? = null,
    val hiddenPackageNames: List<String> = emptyList(),
    val activeModulePackages: List<String> = emptyList(),
    val hostInstalledModulePackages: List<String> = emptyList(),
    val sandboxPackageNames: List<String> = emptyList(),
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
    fun resolvedProcessName(): String = targetProcessName.ifBlank { packageRecord.packageName }
}

@Serializable
data class SlotHeartbeatPayload(
    val slotIndex: Int,
    val packageName: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val pid: Int,
)

@Serializable
data class ModuleLoadFailureDto(val modulePackage: String, val code: String, val message: String)

@Serializable
data class GuestTelemetryPayload(
    val slotIndex: Int,
    val packageName: String,
    val hiddenApiExempted: Boolean,
    val nativeIoReady: Boolean,
    val nativeIoBackend: String,
    val activeHookCount: Int,
    val ruleCount: Int,
    val activeBinderProxyCount: Int,
    val xposedReady: Boolean,
    val loadedModulePackages: List<String> = emptyList(),
    val moduleLoadFailures: List<ModuleLoadFailureDto> = emptyList(),
    val xposedLazySkipped: Boolean = false,
    val seccompInstalled: Boolean = false,
    val seccompTrapCount: Long = 0L,
    val seccompRedirectCount: Long = 0L,
    val seccompProcVirtualizedCount: Long = 0L,
)

@Serializable
data class CrashLoopPayload(
    val slotIndex: Int,
    val packageName: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val attemptCount: Int,
    val windowMs: Long,
    val message: String,
)
