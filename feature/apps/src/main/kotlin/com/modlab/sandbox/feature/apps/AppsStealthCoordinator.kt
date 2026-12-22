package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.repository.AppStealthPolicyRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.AppStealthMode
import com.modlab.sandbox.core.model.AppStealthPolicyOverride
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AppsStealthCoordinator(
    private val repository: AppStealthPolicyRepository?,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AppsUiState>,
    private val onInfo: (String) -> Unit,
    private val onError: (ModLabError) -> Unit,
) {
    fun observeOverrides() {
        val repo = repository ?: return
        scope.launch(dispatchers.main) {
            repo.observeAllOverrides()
                .flowOn(dispatchers.io)
                .catch { /* keep existing override map */ }
                .collect { result ->
                    if (result is AppResult.Success) {
                        val map = result.data.associateBy { overrideKey(it.packageName, it.userId) }
                        uiState.update { state ->
                            val currentSheet = state.stealthSheet
                            val updatedSheet = currentSheet?.let { sheet ->
                                val latest = map[sheet.app.instanceKey]
                                sheet.copy(
                                    mode = latest?.mode ?: sheet.mode,
                                    customPolicy = latest?.policy ?: sheet.customPolicy,
                                )
                            }
                            state.copy(
                                customStealthOverrides = map,
                                stealthSheet = updatedSheet,
                            )
                        }
                    }
                }
        }
    }

    fun handleEvent(event: AppsUiEvent.StealthEvent) {
        when (event) {
            is AppsUiEvent.OpenStealthPolicySheet -> openSheet(event.app)
            AppsUiEvent.DismissStealthPolicySheet -> uiState.update { it.copy(stealthSheet = null) }
            is AppsUiEvent.SelectAppStealthMode -> updateMode(event.mode)
            is AppsUiEvent.UpdateAppStealthPolicy -> updatePolicy(event.transform)
        }
    }

    private fun openSheet(app: VirtualApp) {
        val state = uiState.value
        val existing = state.customStealthOverrides[app.instanceKey]
        val initialMode = existing?.mode ?: AppStealthMode.FOLLOW_GLOBAL
        val initialPolicy = existing?.policy ?: state.globalStealthPolicy
        uiState.update {
            it.copy(
                stealthSheet = AppStealthSheetState(
                    app = app,
                    mode = initialMode,
                    customPolicy = initialPolicy,
                    globalPolicy = state.globalStealthPolicy,
                ),
            )
        }
    }

    private fun updateMode(mode: AppStealthMode) {
        val sheet = uiState.value.stealthSheet ?: return
        val nextPolicy = if (mode == AppStealthMode.CUSTOM && !sheet.customPolicy.enabled) {
            sheet.customPolicy.copy(enabled = true)
        } else {
            sheet.customPolicy
        }
        val updatedSheet = sheet.copy(mode = mode, customPolicy = nextPolicy, isSaving = true)
        uiState.update { it.copy(stealthSheet = updatedSheet) }
        persistOverride(updatedSheet.app, mode, nextPolicy, announceModeChange = true)
    }

    private fun updatePolicy(transform: (StealthPolicy) -> StealthPolicy) {
        val sheet = uiState.value.stealthSheet ?: return
        val nextPolicy = transform(sheet.customPolicy)
        val updatedSheet = sheet.copy(mode = AppStealthMode.CUSTOM, customPolicy = nextPolicy, isSaving = true)
        uiState.update { it.copy(stealthSheet = updatedSheet) }
        persistOverride(updatedSheet.app, AppStealthMode.CUSTOM, nextPolicy, announceModeChange = false)
    }

    private fun persistOverride(
        app: VirtualApp,
        mode: AppStealthMode,
        policy: StealthPolicy,
        announceModeChange: Boolean,
    ) {
        val repo = repository
        if (repo == null) {
            uiState.update { state -> state.copy(stealthSheet = state.stealthSheet?.copy(isSaving = false)) }
            return
        }
        scope.launch(dispatchers.main) {
            val result = withContext(dispatchers.io) {
                if (mode == AppStealthMode.FOLLOW_GLOBAL) {
                    repo.clearOverride(app.packageName, app.userId)
                } else {
                    repo.saveOverride(
                        AppStealthPolicyOverride(
                            packageName = app.packageName,
                            userId = app.userId,
                            mode = mode,
                            policy = policy,
                        ),
                    )
                }
            }
            uiState.update { state -> state.copy(stealthSheet = state.stealthSheet?.copy(isSaving = false)) }
            when (result) {
                is AppResult.Failure -> onError(result.error)

                is AppResult.Success -> if (announceModeChange) {
                    val label = if (mode == AppStealthMode.CUSTOM) "独立隐身与防检测" else "跟随全局隐身与防检测"
                    onInfo("${app.displayTitle} 已切换为$label（重启后生效）")
                }
            }
        }
    }

    companion object {
        fun overrideKey(packageName: String, userId: Int): String = "$packageName:$userId"
    }
}
