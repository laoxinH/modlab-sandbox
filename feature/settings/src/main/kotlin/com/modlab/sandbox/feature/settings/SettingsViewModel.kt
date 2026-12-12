package com.modlab.sandbox.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.engine.api.EngineDiagnosticsProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val preferencesRepository: UserPreferencesRepository,
    private val diagnosticsProvider: EngineDiagnosticsProvider,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow(
        SettingsUiState(engineHealth = diagnosticsProvider.health.value),
    )
    val uiState: StateFlow<SettingsUiState> = mutableUiState.asStateFlow()

    init {
        observePreferences()
        observeEngineHealth()
    }

    fun onEvent(event: SettingsUiEvent) {
        when (event) {
            is SettingsUiEvent.RefreshStoragePermission -> mutableUiState.update {
                it.copy(hasAllFilesAccess = event.granted)
            }

            SettingsUiEvent.ResetDefaults -> updatePreference(successMessage = MSG_RESET_DEFAULTS) {
                preferencesRepository.resetToDefaults()
            }

            SettingsUiEvent.DismissErrorBanner -> mutableUiState.update { it.copy(bannerError = null) }

            SettingsUiEvent.ConsumeSnackbar -> mutableUiState.update { it.copy(snackbarMessage = null) }

            else -> handlePreferenceEvent(event)
        }
    }

    private fun handlePreferenceEvent(event: SettingsUiEvent) {
        when (event) {
            is SettingsUiEvent.SelectThemeMode -> updatePreference {
                preferencesRepository.setThemeMode(event.mode)
            }

            is SettingsUiEvent.SetDynamicColorEnabled -> updatePreference {
                preferencesRepository.setDynamicColorEnabled(event.enabled)
            }

            is SettingsUiEvent.SetShowSandboxIconBadge -> updatePreference {
                preferencesRepository.setShowSandboxIconBadge(event.enabled)
            }

            is SettingsUiEvent.SetSandboxIconBadgePosition -> updatePreference {
                preferencesRepository.setSandboxIconBadgePosition(event.position)
            }

            is SettingsUiEvent.SetXposedEnabled -> updatePreference {
                preferencesRepository.setXposedEnabled(event.enabled)
            }

            is SettingsUiEvent.SetXposedDebugLogEnabled -> updatePreference {
                preferencesRepository.setXposedDebugLogEnabled(event.enabled)
            }

            is SettingsUiEvent.SetNativeIoEnabled -> updatePreference {
                preferencesRepository.setNativeIoEnabled(event.enabled)
            }

            is SettingsUiEvent.SetNativeIoDebugLogEnabled -> updatePreference {
                preferencesRepository.setNativeIoDebugLogEnabled(event.enabled)
            }

            is SettingsUiEvent.SetSharedPublicDirectoryEnabled -> updatePreference {
                preferencesRepository.setSharedPublicDirectoryEnabled(event.directory, event.enabled)
            }

            is SettingsUiEvent.UpdateStealthPolicy -> updatePreference {
                preferencesRepository.setStealthPolicy(event.policy)
            }

            else -> Unit
        }
    }

    private fun observePreferences() {
        viewModelScope.launch(dispatchers.main) {
            preferencesRepository.observePreferences().collect { result ->
                when (result) {
                    is AppResult.Success -> mutableUiState.update { current ->
                        current.copy(
                            preferences = result.data,
                            iconBadgePolicy = result.data.iconBadgePolicy,
                            isLoading = false,
                        )
                    }

                    is AppResult.Failure -> handleError(result.error)
                }
            }
        }
    }

    private fun observeEngineHealth() {
        viewModelScope.launch(dispatchers.main) {
            diagnosticsProvider.health.collect { snapshot ->
                mutableUiState.update { current ->
                    current.copy(
                        engineHealth = snapshot,
                        runtimeSpecs = SettingsUiState.buildRuntimeSpecs(snapshot),
                    )
                }
            }
        }
    }

    private fun updatePreference(successMessage: String? = null, action: suspend () -> AppResult<Unit>) {
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(isUpdating = true, bannerError = null) }
            val result = withContext(dispatchers.io) { action() }
            when (result) {
                is AppResult.Success -> mutableUiState.update { current ->
                    current.copy(
                        isUpdating = false,
                        snackbarMessage = successMessage ?: current.snackbarMessage,
                    )
                }

                is AppResult.Failure -> handleError(result.error)
            }
        }
    }

    private fun handleError(error: ModLabError) {
        mutableUiState.update { current ->
            current.copy(
                isLoading = false,
                isUpdating = false,
                bannerError = error,
                snackbarMessage = ModLabErrorFormatter.toSnackbarMessage(error),
            )
        }
    }

    companion object {
        const val MSG_RESET_DEFAULTS = "已恢复默认设置"
    }
}
