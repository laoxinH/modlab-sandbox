package com.modlab.sandbox.core.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferenceKeys
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.preferences.toUserPreferences
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.StealthPolicy
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Suppress("TooManyFunctions")
interface UserPreferencesRepository {
    fun observePreferences(): Flow<AppResult<UserPreferences>>

    suspend fun setThemeMode(mode: ThemeMode): AppResult<Unit>

    suspend fun setDynamicColorEnabled(enabled: Boolean): AppResult<Unit>

    suspend fun setXposedEnabled(enabled: Boolean): AppResult<Unit>

    suspend fun setXposedDebugLogEnabled(enabled: Boolean): AppResult<Unit>

    suspend fun setNativeIoEnabled(enabled: Boolean): AppResult<Unit>

    suspend fun setNativeIoDebugLogEnabled(enabled: Boolean): AppResult<Unit>

    suspend fun setSharedPublicDirectoryEnabled(directory: SharedPublicDirectory, enabled: Boolean): AppResult<Unit>

    suspend fun setStealthPolicy(policy: StealthPolicy): AppResult<Unit>

    suspend fun setIconBadgePolicy(policy: IconBadgePolicy): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun setShowSandboxIconBadge(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun setSandboxIconBadgePosition(position: IconBadgePosition): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun setSandboxIconBadgeStyle(style: IconBadgeStyle): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun setShowModulesInAppList(show: Boolean): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun completeOnboarding(
        termsVersion: Int = UserPreferences.CURRENT_TERMS_VERSION,
        enableDefaultPublicDirectories: Boolean = false,
    ): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun resetToDefaults(): AppResult<Unit>
}

@Suppress("TooManyFunctions")
@Singleton
class DefaultUserPreferencesRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    private val dispatchers: DispatcherProvider,
) : UserPreferencesRepository {
    override fun observePreferences(): Flow<AppResult<UserPreferences>> = dataStore.data
        .toSafeStorageFlow(
            dispatcher = dispatchers.io,
            location = STORAGE_LOCATION,
            code = CODE_PREF_READ_FAILED,
        ) { preferences ->
            preferences.toUserPreferences()
        }

    override suspend fun setThemeMode(mode: ThemeMode): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.THEME_MODE.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.THEME_MODE] = mode.name
    }

    override suspend fun setDynamicColorEnabled(enabled: Boolean): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.DYNAMIC_COLOR_ENABLED.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.DYNAMIC_COLOR_ENABLED] = enabled
    }

    override suspend fun setXposedEnabled(enabled: Boolean): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.XPOSED_ENABLED.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.XPOSED_ENABLED] = enabled
    }

    override suspend fun setXposedDebugLogEnabled(enabled: Boolean): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.XPOSED_DEBUG_LOG_ENABLED.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.XPOSED_DEBUG_LOG_ENABLED] = enabled
    }

    override suspend fun setNativeIoEnabled(enabled: Boolean): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.NATIVE_IO_ENABLED.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.NATIVE_IO_ENABLED] = enabled
    }

    override suspend fun setNativeIoDebugLogEnabled(enabled: Boolean): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.NATIVE_IO_DEBUG_LOG_ENABLED.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.NATIVE_IO_DEBUG_LOG_ENABLED] = enabled
    }

    override suspend fun setSharedPublicDirectoryEnabled(
        directory: SharedPublicDirectory,
        enabled: Boolean,
    ): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.SHARED_PUBLIC_DIRECTORIES.name,
    ) { prefs ->
        val current = prefs[UserPreferenceKeys.SHARED_PUBLIC_DIRECTORIES].orEmpty()
        prefs[UserPreferenceKeys.SHARED_PUBLIC_DIRECTORIES] = if (enabled) {
            current + directory.name
        } else {
            current - directory.name
        }
    }

    override suspend fun setStealthPolicy(policy: StealthPolicy): AppResult<Unit> = editPreferences(
        keyName = "stealth_policy",
    ) { prefs ->
        prefs[UserPreferenceKeys.STEALTH_ENABLED] = policy.enabled
        prefs[UserPreferenceKeys.STEALTH_HIDE_PROC_MAPS] = policy.hideProcMapsAndMountInfo
        prefs[UserPreferenceKeys.STEALTH_SPOOF_SIGNATURE] = policy.spoofOriginalSignature
        prefs[UserPreferenceKeys.STEALTH_HIDE_HOST_PACKAGES] = policy.hideHostAndXposedPackages
        prefs[UserPreferenceKeys.STEALTH_SPOOF_CODE_PATH] = policy.spoofProcessAndCodePath
        prefs[UserPreferenceKeys.STEALTH_LAZY_XPOSED] = policy.lazyLoadXposedRuntime
        prefs[UserPreferenceKeys.STEALTH_INTERCEPT_RAW_SYSCALL] = policy.interceptRawSyscall
        prefs[UserPreferenceKeys.STEALTH_INSTALLER_PACKAGE] = policy.spoofedInstallerPackage
    }

    override suspend fun setIconBadgePolicy(policy: IconBadgePolicy): AppResult<Unit> = editPreferences(
        keyName = "icon_badge_policy",
    ) { prefs ->
        prefs[UserPreferenceKeys.SHOW_SANDBOX_ICON_BADGE] = policy.enabled
        prefs[UserPreferenceKeys.SANDBOX_ICON_BADGE_POSITION] = policy.position.name
        prefs[UserPreferenceKeys.SANDBOX_ICON_BADGE_STYLE] = policy.style.name
    }

    override suspend fun setShowSandboxIconBadge(enabled: Boolean): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.SHOW_SANDBOX_ICON_BADGE.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.SHOW_SANDBOX_ICON_BADGE] = enabled
    }

    override suspend fun setSandboxIconBadgePosition(position: IconBadgePosition): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.SANDBOX_ICON_BADGE_POSITION.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.SANDBOX_ICON_BADGE_POSITION] = position.name
    }

    override suspend fun setSandboxIconBadgeStyle(style: IconBadgeStyle): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.SANDBOX_ICON_BADGE_STYLE.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.SANDBOX_ICON_BADGE_STYLE] = style.name
    }

    override suspend fun setShowModulesInAppList(show: Boolean): AppResult<Unit> = editPreferences(
        keyName = UserPreferenceKeys.SHOW_MODULES_IN_APP_LIST.name,
    ) { prefs ->
        prefs[UserPreferenceKeys.SHOW_MODULES_IN_APP_LIST] = show
    }

    override suspend fun completeOnboarding(
        termsVersion: Int,
        enableDefaultPublicDirectories: Boolean,
    ): AppResult<Unit> = editPreferences(keyName = "onboarding_complete") { prefs ->
        prefs[UserPreferenceKeys.ACCEPTED_TERMS_VERSION] = termsVersion
        prefs[UserPreferenceKeys.ONBOARDING_COMPLETED] = true
        if (enableDefaultPublicDirectories) {
            prefs[UserPreferenceKeys.SHARED_PUBLIC_DIRECTORIES] =
                UserPreferences.DEFAULT_ONBOARDING_SHARED_DIRECTORIES.mapTo(linkedSetOf()) { it.name }
        }
    }

    override suspend fun resetToDefaults(): AppResult<Unit> = editPreferences(keyName = "reset") { prefs ->
        val savedTermsVersion = prefs[UserPreferenceKeys.ACCEPTED_TERMS_VERSION]
        val savedOnboardingCompleted = prefs[UserPreferenceKeys.ONBOARDING_COMPLETED]
        prefs.clear()
        if (savedTermsVersion != null) {
            prefs[UserPreferenceKeys.ACCEPTED_TERMS_VERSION] = savedTermsVersion
        }
        if (savedOnboardingCompleted != null) {
            prefs[UserPreferenceKeys.ONBOARDING_COMPLETED] = savedOnboardingCompleted
        }
    }

    private suspend fun editPreferences(keyName: String, transform: (MutablePreferences) -> Unit): AppResult<Unit> =
        safeStorageCall(
            dispatcher = dispatchers.io,
            location = STORAGE_LOCATION,
            code = CODE_PREF_WRITE_FAILED,
            context = mapOf("key" to keyName),
        ) {
            dataStore.edit { prefs -> transform(prefs) }
        }

    companion object {
        private const val STORAGE_LOCATION = "datastore:user_preferences"
        const val CODE_PREF_READ_FAILED = "APP_STORE_PREF_001"
        const val CODE_PREF_WRITE_FAILED = "APP_STORE_PREF_002"
    }
}
