package com.modlab.sandbox.core.data.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.modlab.sandbox.core.model.SharedPublicDirectory

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    ;

    companion object {
        fun fromStoredValue(raw: String?): ThemeMode = entries.firstOrNull { it.name == raw } ?: SYSTEM
    }
}

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColorEnabled: Boolean = true,
    val xposedEnabled: Boolean = true,
    val xposedDebugLogEnabled: Boolean = false,
    val nativeIoEnabled: Boolean = true,
    val nativeIoDebugLogEnabled: Boolean = false,
    val sharedPublicDirectories: Set<SharedPublicDirectory> = emptySet(),
)

internal object UserPreferenceKeys {
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val DYNAMIC_COLOR_ENABLED = booleanPreferencesKey("dynamic_color_enabled")
    val XPOSED_ENABLED = booleanPreferencesKey("xposed_enabled")
    val XPOSED_DEBUG_LOG_ENABLED = booleanPreferencesKey("xposed_debug_log_enabled")
    val NATIVE_IO_ENABLED = booleanPreferencesKey("native_io_enabled")
    val NATIVE_IO_DEBUG_LOG_ENABLED = booleanPreferencesKey("native_io_debug_log_enabled")
    val SHARED_PUBLIC_DIRECTORIES = stringSetPreferencesKey("shared_public_directories")
}

internal fun Preferences.toUserPreferences(): UserPreferences = UserPreferences(
    themeMode = ThemeMode.fromStoredValue(this[UserPreferenceKeys.THEME_MODE]),
    dynamicColorEnabled = this[UserPreferenceKeys.DYNAMIC_COLOR_ENABLED] ?: true,
    xposedEnabled = this[UserPreferenceKeys.XPOSED_ENABLED] ?: true,
    xposedDebugLogEnabled = this[UserPreferenceKeys.XPOSED_DEBUG_LOG_ENABLED] ?: false,
    nativeIoEnabled = this[UserPreferenceKeys.NATIVE_IO_ENABLED] ?: true,
    nativeIoDebugLogEnabled = this[UserPreferenceKeys.NATIVE_IO_DEBUG_LOG_ENABLED] ?: false,
    sharedPublicDirectories = this[UserPreferenceKeys.SHARED_PUBLIC_DIRECTORIES]
        .orEmpty()
        .mapNotNull(SharedPublicDirectory::fromStoredName)
        .toSet(),
)
