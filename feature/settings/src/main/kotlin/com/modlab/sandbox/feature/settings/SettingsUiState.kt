package com.modlab.sandbox.feature.settings

import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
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
    val isLoading: Boolean = true,
    val isUpdating: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val engineHealth: EngineHealthSnapshot? = null,
    val runtimeSpecs: List<RuntimeEnvironmentSpec> = DEFAULT_RUNTIME_SPECS,
    val bannerError: ModLabError? = null,
    val snackbarMessage: String? = null,
) {
    companion object {
        const val MAX_PROCESS_SLOTS = 16

        val DEFAULT_RUNTIME_SPECS: List<RuntimeEnvironmentSpec> = listOf(
            RuntimeEnvironmentSpec(
                id = RuntimeSpecId.ANDROID_BASELINE,
                title = "系统运行基线",
                value = "Android 15–17+ (minSdk 35)",
                detail = "现代 Android API 35–37+ 沙盒适配",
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
                value = "LSPlant + libxposed API 102",
                detail = "现代 Chain 拦截器链与模块异常隔离",
            ),
            RuntimeEnvironmentSpec(
                id = RuntimeSpecId.NATIVE_IO_BACKEND,
                title = "Native IO 隔离后端",
                value = "ByteHook PltHookBackend",
                detail = "自动模式 PLT Hook 路径重定向引擎",
            ),
        )
    }
}

sealed interface SettingsUiEvent {
    data class SelectThemeMode(val mode: ThemeMode) : SettingsUiEvent

    data class SetDynamicColorEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetXposedEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetXposedDebugLogEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetNativeIoEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetNativeIoDebugLogEnabled(val enabled: Boolean) : SettingsUiEvent

    data class SetSharedPublicDirectoryEnabled(val directory: SharedPublicDirectory, val enabled: Boolean) :
        SettingsUiEvent

    data class RefreshStoragePermission(val granted: Boolean) : SettingsUiEvent

    data object ResetDefaults : SettingsUiEvent

    data object DismissErrorBanner : SettingsUiEvent

    data object ConsumeSnackbar : SettingsUiEvent
}
