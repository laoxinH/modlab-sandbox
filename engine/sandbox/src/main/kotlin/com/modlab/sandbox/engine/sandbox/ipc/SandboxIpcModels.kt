package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import kotlinx.serialization.Serializable

/**
 * Classifies the runtime role of the current process inside ModLab Sandbox.
 */
sealed interface ProcessRole {
    data object HostMain : ProcessRole

    data class GuestSlot(val slotIndex: Int) : ProcessRole

    data class Auxiliary(val processName: String) : ProcessRole

    companion object {
        fun resolve(processName: String?, hostPackageName: String): ProcessRole {
            if (processName.isNullOrBlank() || processName == hostPackageName) {
                return HostMain
            }
            val slotPrefix = "$hostPackageName:p"
            if (processName.startsWith(slotPrefix)) {
                val parsed = processName.removePrefix(slotPrefix).toIntOrNull()
                if (parsed != null && StubComponentNames.isValidSlotIndex(parsed)) {
                    return GuestSlot(parsed)
                }
            }
            return Auxiliary(processName)
        }
    }
}

object SandboxIpcContract {
    const val AUTHORITY_SUFFIX = ".sandbox.ipc"
    const val METHOD_FETCH_LAUNCH_CONFIG = "fetch_launch_config"
    const val METHOD_REPORT_SLOT_HEARTBEAT = "report_slot_heartbeat"
    const val METHOD_REPORT_TELEMETRY = "report_telemetry"

    const val KEY_PACKAGE_NAME = "package_name"
    const val KEY_USER_ID = "user_id"
    const val KEY_SLOT_INDEX = "slot_index"
    const val KEY_PAYLOAD_JSON = "payload_json"
    const val KEY_OK = "ok"
    const val KEY_ERROR_CODE = "error_code"
    const val KEY_ERROR_MESSAGE = "error_message"

    fun authority(hostPackageName: String): String = "$hostPackageName$AUTHORITY_SUFFIX"
}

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
)

@Serializable
data class ModuleScopeDto(
    val modulePackageName: String,
    val targetPackageName: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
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
    val debugLogging: Boolean = false,
)

@Serializable
data class SlotHeartbeatPayload(
    val slotIndex: Int,
    val packageName: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val pid: Int,
)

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
)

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
    components = components.map { c ->
        VirtualComponentDto(
            packageName = c.packageName,
            className = c.className,
            kind = c.kind.name,
            processName = c.processName,
            exported = c.exported,
            permission = c.permission,
            authorities = c.authorities,
            intentFilters = c.intentFilters.map { f ->
                IntentFilterDto(
                    actions = f.actions.toList(),
                    categories = f.categories.toList(),
                    schemes = f.schemes.toList(),
                    mimeTypes = f.mimeTypes.toList(),
                    authorities = f.authorities.toList(),
                )
            },
        )
    },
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
    components = components.map { c ->
        VirtualComponentRecord(
            packageName = c.packageName,
            className = c.className,
            kind = VirtualComponentKind.entries.firstOrNull { it.name == c.kind } ?: VirtualComponentKind.ACTIVITY,
            processName = c.processName,
            exported = c.exported,
            permission = c.permission,
            authorities = c.authorities,
            intentFilters = c.intentFilters.map { f ->
                VirtualIntentFilter(
                    actions = f.actions.toSet(),
                    categories = f.categories.toSet(),
                    schemes = f.schemes.toSet(),
                    mimeTypes = f.mimeTypes.toSet(),
                    authorities = f.authorities.toSet(),
                )
            },
        )
    },
)

fun XposedModule.toDto(): XposedModuleDto = XposedModuleDto(
    packageName = packageName,
    name = name,
    versionName = versionName,
    apiVersion = apiVersion,
    source = source.name,
    apkPath = apkPath,
    isEnabled = isEnabled,
)

fun XposedModuleDto.toDomain(): XposedModule = XposedModule(
    packageName = packageName,
    name = name,
    versionName = versionName,
    apiVersion = apiVersion,
    source = ModuleSource.entries.firstOrNull { it.name == source } ?: ModuleSource.LOCAL_IMPORTED,
    apkPath = apkPath,
    isEnabled = isEnabled,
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
