package com.modlab.sandbox.feature.settings

import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.settings.update.GitHubReleaseInfo
import kotlinx.serialization.Serializable

@Serializable
data object SettingsDestination

enum class RuntimeSpecId {
    ANDROID_BASELINE,
    ABI_PAGE_SIZE,
    XPOSED_RUNTIME,
    NATIVE_IO_BACKEND,
}

data class RuntimeEnvironmentSpec(val id: RuntimeSpecId, val title: String, val value: String, val detail: String)

data class SettingsUiState(
    val preferences: UserPreferences = UserPreferences(),
    val iconBadgePolicy: IconBadgePolicy = preferences.iconBadgePolicy,
    val isLoading: Boolean = true,
    val isUpdating: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val engineHealth: EngineHealthSnapshot? = null,
    val runtimeSpecs: List<RuntimeEnvironmentSpec> = buildRuntimeSpecs(engineHealth),
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: GitHubReleaseInfo? = null,
    val bannerError: ModLabError? = null,
    val snackbarMessage: String? = null,
) {
    companion object {
        const val MAX_PROCESS_SLOTS = 16
        const val DEFAULT_NATIVE_IO_BACKEND = "LSPLT"

        fun nativeIoBackendSpec(backendName: String?): RuntimeEnvironmentSpec {
            val resolvedBackend = backendName?.takeIf { it.isNotBlank() } ?: DEFAULT_NATIVE_IO_BACKEND
            val detail = when (resolvedBackend.uppercase()) {
                "LSPLT" -> "LSPlt 原生 PLT Hook 路径重定向引擎（零 libbytehook 依赖）"
                "BYTEHOOK" -> "ByteHook 自动模式 PLT Hook 路径重定向引擎"
                else -> "$resolvedBackend PltHookBackend 路径重定向引擎"
            }
            return RuntimeEnvironmentSpec(
                id = RuntimeSpecId.NATIVE_IO_BACKEND,
                title = "Native IO 隔离后端",
                value = "$resolvedBackend PltHookBackend",
                detail = detail,
            )
        }

        fun buildRuntimeSpecs(engineHealth: EngineHealthSnapshot? = null): List<RuntimeEnvironmentSpec> = listOf(
            RuntimeEnvironmentSpec(
                id = RuntimeSpecId.ANDROID_BASELINE,
                title = "系统运行基线",
                value = "Android 14–17+ (minSdk 34)",
                detail = "现代 Android API 34–37+ 沙盒适配",
            ),
            RuntimeEnvironmentSpec(
                id = RuntimeSpecId.ABI_PAGE_SIZE,
                title = "指令集与页对齐",
                value = "arm64-v8a / 16KB Page Size",
                detail = "全链路 64 位原生库与 16KB ELF 对齐",
            ),
            RuntimeEnvironmentSpec(
                id = RuntimeSpecId.XPOSED_RUNTIME,
                title = "ART / Xposed 运行时",
                value = "LSPlant + API 101–102 / 旧版 82–93",
                detail = "现代 Chain 拦截器链、隔离旧版兼容层与模块异常隔离",
            ),
            nativeIoBackendSpec(engineHealth?.nativeIoBackend),
        )

        val DEFAULT_RUNTIME_SPECS: List<RuntimeEnvironmentSpec> = buildRuntimeSpecs()
    }
}

sealed interface SettingsUiEvent {
    data class SelectThemeMode(val mode: ThemeMode) : SettingsUiEvent

    data class SetDynamicColorEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetShowSandboxIconBadge(val enabled: Boolean) : SettingsUiEvent

    data class SetSandboxIconBadgePosition(val position: IconBadgePosition) : SettingsUiEvent

    data class SetSandboxIconBadgeStyle(val style: IconBadgeStyle) : SettingsUiEvent

    data class SetXposedEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetXposedDebugLogEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetNativeIoEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetNativeIoDebugLogEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetSharedPublicDirectoryEnabled(val directory: SharedPublicDirectory, val enabled: Boolean) :
        SettingsUiEvent

    data class UpdateStealthPolicy(val policy: StealthPolicy) : SettingsUiEvent

    data class RefreshStoragePermission(val granted: Boolean) : SettingsUiEvent

    data object CheckForUpdates : SettingsUiEvent

    data object DismissUpdateDialog : SettingsUiEvent

    data class ShowInfoMessage(val message: String) : SettingsUiEvent

    data object ResetDefaults : SettingsUiEvent

    data object DismissErrorBanner : SettingsUiEvent

    data object ConsumeSnackbar : SettingsUiEvent
}
