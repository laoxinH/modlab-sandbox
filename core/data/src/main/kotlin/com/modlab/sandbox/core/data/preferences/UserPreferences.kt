package com.modlab.sandbox.core.data.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.StealthPolicy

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
    val stealthPolicy: StealthPolicy = StealthPolicy(),
    val iconBadgePolicy: IconBadgePolicy = IconBadgePolicy(),
    val showModulesInAppList: Boolean = false,
    val acceptedTermsVersion: Int = 0,
    val onboardingCompleted: Boolean = false,
) {
    val showSandboxIconBadge: Boolean
        get() = iconBadgePolicy.enabled

    val sandboxIconBadgePosition: IconBadgePosition
        get() = iconBadgePolicy.position

    val sandboxIconBadgeStyle: IconBadgeStyle
        get() = iconBadgePolicy.style

    val needsOnboarding: Boolean
        get() = !onboardingCompleted || acceptedTermsVersion < CURRENT_TERMS_VERSION

    companion object {
        const val CURRENT_TERMS_VERSION: Int = 1

        val DEFAULT_ONBOARDING_SHARED_DIRECTORIES: Set<SharedPublicDirectory> = setOf(
            SharedPublicDirectory.DOWNLOAD,
            SharedPublicDirectory.DCIM,
            SharedPublicDirectory.PICTURES,
            SharedPublicDirectory.DOCUMENTS,
        )
    }
}

internal object UserPreferenceKeys {
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val DYNAMIC_COLOR_ENABLED = booleanPreferencesKey("dynamic_color_enabled")
    val XPOSED_ENABLED = booleanPreferencesKey("xposed_enabled")
    val XPOSED_DEBUG_LOG_ENABLED = booleanPreferencesKey("xposed_debug_log_enabled")
    val NATIVE_IO_ENABLED = booleanPreferencesKey("native_io_enabled")
    val NATIVE_IO_DEBUG_LOG_ENABLED = booleanPreferencesKey("native_io_debug_log_enabled")
    val SHARED_PUBLIC_DIRECTORIES = stringSetPreferencesKey("shared_public_directories")
    val STEALTH_ENABLED = booleanPreferencesKey("stealth_enabled")
    val STEALTH_HIDE_PROC_MAPS = booleanPreferencesKey("stealth_hide_proc_maps")
    val STEALTH_SPOOF_SIGNATURE = booleanPreferencesKey("stealth_spoof_signature")
    val STEALTH_HIDE_HOST_PACKAGES = booleanPreferencesKey("stealth_hide_host_packages")
    val STEALTH_SPOOF_CODE_PATH = booleanPreferencesKey("stealth_spoof_code_path")
    val STEALTH_LAZY_XPOSED = booleanPreferencesKey("stealth_lazy_xposed")
    val STEALTH_INTERCEPT_RAW_SYSCALL = booleanPreferencesKey("stealth_intercept_raw_syscall")
    val STEALTH_INSTALLER_PACKAGE = stringPreferencesKey("stealth_installer_package")
    val SHOW_SANDBOX_ICON_BADGE = booleanPreferencesKey("show_sandbox_icon_badge")
    val SANDBOX_ICON_BADGE_POSITION = stringPreferencesKey("sandbox_icon_badge_position")
    val SANDBOX_ICON_BADGE_STYLE = stringPreferencesKey("sandbox_icon_badge_style")
    val SHOW_MODULES_IN_APP_LIST = booleanPreferencesKey("show_modules_in_app_list")
    val ACCEPTED_TERMS_VERSION = intPreferencesKey("accepted_terms_version")
    val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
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
    stealthPolicy = toStealthPolicy(),
    iconBadgePolicy = toIconBadgePolicy(),
    showModulesInAppList = this[UserPreferenceKeys.SHOW_MODULES_IN_APP_LIST] ?: false,
    acceptedTermsVersion = this[UserPreferenceKeys.ACCEPTED_TERMS_VERSION] ?: 0,
    onboardingCompleted = this[UserPreferenceKeys.ONBOARDING_COMPLETED] ?: false,
)

private fun Preferences.toStealthPolicy(): StealthPolicy = StealthPolicy(
    enabled = this[UserPreferenceKeys.STEALTH_ENABLED] ?: true,
    hideProcMapsAndMountInfo = this[UserPreferenceKeys.STEALTH_HIDE_PROC_MAPS] ?: true,
    spoofOriginalSignature = this[UserPreferenceKeys.STEALTH_SPOOF_SIGNATURE] ?: true,
    hideHostAndXposedPackages = this[UserPreferenceKeys.STEALTH_HIDE_HOST_PACKAGES] ?: true,
    spoofProcessAndCodePath = this[UserPreferenceKeys.STEALTH_SPOOF_CODE_PATH] ?: true,
    lazyLoadXposedRuntime = this[UserPreferenceKeys.STEALTH_LAZY_XPOSED] ?: true,
    interceptRawSyscall = this[UserPreferenceKeys.STEALTH_INTERCEPT_RAW_SYSCALL] ?: false,
    spoofedInstallerPackage = this[UserPreferenceKeys.STEALTH_INSTALLER_PACKAGE]
        ?: StealthPolicy.DEFAULT_INSTALLER_PACKAGE,
)

private fun Preferences.toIconBadgePolicy(): IconBadgePolicy = IconBadgePolicy(
    enabled = this[UserPreferenceKeys.SHOW_SANDBOX_ICON_BADGE] ?: true,
    position = IconBadgePosition.fromStoredName(this[UserPreferenceKeys.SANDBOX_ICON_BADGE_POSITION]),
    style = IconBadgeStyle.fromStoredName(this[UserPreferenceKeys.SANDBOX_ICON_BADGE_STYLE]),
)
