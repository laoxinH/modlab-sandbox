package com.modlab.sandbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.error.AppResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface MainActivityUiState {
    val shouldKeepSplashScreen: Boolean
        get() = this is Loading

    val useDynamicColor: Boolean
        get() = when (this) {
            Loading -> true
            is Ready -> dynamicColorEnabled
        }

    fun resolveDarkTheme(isSystemInDarkTheme: Boolean): Boolean = when (this) {
        Loading -> isSystemInDarkTheme

        is Ready -> when (themeMode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    }

    data object Loading : MainActivityUiState

    data class Ready(val themeMode: ThemeMode = ThemeMode.SYSTEM, val dynamicColorEnabled: Boolean = true) :
        MainActivityUiState
}

@HiltViewModel
class MainActivityViewModel @Inject constructor(
    private val preferencesRepository: UserPreferencesRepository,
    private val dispatchers: DispatcherProvider,
    private val logger: ModLabLogger,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow<MainActivityUiState>(MainActivityUiState.Loading)
    val uiState: StateFlow<MainActivityUiState> = mutableUiState.asStateFlow()

    init {
        observePreferences()
    }

    private fun observePreferences() {
        viewModelScope.launch(dispatchers.main) {
            preferencesRepository.observePreferences()
                .catch { cause ->
                    if (cause is CancellationException) throw cause
                    logger.e(
                        tag = TAG,
                        message = "Unexpected failure while observing user preferences",
                        throwable = cause,
                    )
                    fallbackToReadyIfLoading()
                }
                .collect { result ->
                    when (result) {
                        is AppResult.Success -> {
                            mutableUiState.value = MainActivityUiState.Ready(
                                themeMode = result.data.themeMode,
                                dynamicColorEnabled = result.data.dynamicColorEnabled,
                            )
                        }

                        is AppResult.Failure -> {
                            logger.e(
                                tag = TAG,
                                message = "Failed to load user preferences: ${result.error.message}",
                                fields = mapOf("code" to result.error.code),
                                throwable = result.error.cause,
                            )
                            fallbackToReadyIfLoading()
                        }
                    }
                }
        }
    }

    private fun fallbackToReadyIfLoading() {
        mutableUiState.update { current ->
            if (current is MainActivityUiState.Loading) MainActivityUiState.Ready() else current
        }
    }

    companion object {
        private const val TAG = "MainActivityViewModel"
    }
}
