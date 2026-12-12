package com.modlab.sandbox.launch

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.shortcut.SandboxShortcutPinHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject

private enum class SplashHandoffPhase {
    PREWARMING,
    AWAITING_GUEST_FOREGROUND,
    FINISHED_OR_FAILED,
}

/** M3 Expressive splash displayed while a `:pN` guest slot prewarms in background and hands off cleanly. */
@AndroidEntryPoint
class GuestLaunchSplashActivity : ComponentActivity() {
    @Inject
    lateinit var sandboxAppController: SandboxAppController

    @Inject
    lateinit var userPreferencesRepository: UserPreferencesRepository

    @Inject
    lateinit var logger: ModLabLogger

    private var activeRequest by mutableStateOf<GuestLaunchRequest?>(null)
    private var splashState by mutableStateOf<GuestLaunchSplashState>(
        GuestLaunchSplashState.Launching(PHASE_PREPARING),
    )
    private val handoffPhase = MutableStateFlow(SplashHandoffPhase.PREWARMING)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialRequest = parseLaunchRequest(intent)
        if (initialRequest == null) {
            logger.w(TAG, "Refusing to show launch splash for missing or invalid request")
            finish()
            return
        }
        activeRequest = initialRequest
        enableEdgeToEdge()
        setContent {
            val request = activeRequest ?: return@setContent
            val prefsFlow = remember(userPreferencesRepository) {
                userPreferencesRepository.observePreferences()
                    .map { result -> (result as? AppResult.Success)?.data ?: UserPreferences() }
                    .catch { cause ->
                        if (cause is CancellationException) throw cause
                        emit(UserPreferences())
                    }
            }
            val preferences by prefsFlow.collectAsStateWithLifecycle(initialValue = UserPreferences())
            val darkTheme = resolveDarkTheme(preferences.themeMode, isSystemInDarkTheme())
            DisposableEffect(darkTheme) {
                val barStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                onDispose {}
            }
            LaunchedEffect(request) { executeGuestLaunch(request) }
            ModLabTheme(darkTheme = darkTheme, dynamicColor = preferences.dynamicColorEnabled) {
                GuestLaunchSplashScreen(
                    request = request,
                    badgePolicy = preferences.iconBadgePolicy,
                    splashState = splashState,
                    onClose = ::finishWithFade,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextRequest = parseLaunchRequest(intent) ?: return
        handoffPhase.value = SplashHandoffPhase.PREWARMING
        splashState = GuestLaunchSplashState.Launching(PHASE_PREPARING)
        activeRequest = nextRequest
    }

    override fun onStop() {
        super.onStop()
        if (handoffPhase.value == SplashHandoffPhase.AWAITING_GUEST_FOREGROUND && !isFinishing) {
            handoffPhase.value = SplashHandoffPhase.FINISHED_OR_FAILED
            finishWithFade()
        }
    }

    private suspend fun executeGuestLaunch(request: GuestLaunchRequest) {
        handoffPhase.value = SplashHandoffPhase.PREWARMING
        splashState = GuestLaunchSplashState.Launching(PHASE_PREPARING)

        val result = sandboxAppController.launchAppWithProgress(
            packageName = request.packageName,
            userId = request.userId,
            onStageChanged = { stage -> onLaunchStageChanged(stage) },
        )
        when (result) {
            is AppResult.Failure -> {
                handoffPhase.value = SplashHandoffPhase.FINISHED_OR_FAILED
                logger.w(TAG, "Guest launch failed for ${request.packageName}: ${result.error.message}")
                splashState = GuestLaunchSplashState.Failed(result.error)
            }

            is AppResult.Success -> awaitGuestForegroundHandoff(request)
        }
    }

    private fun onLaunchStageChanged(stage: LaunchStage) {
        val message = stageToMessage(stage)
        if (stage == LaunchStage.STARTING_ACTIVITY) {
            handoffPhase.value = SplashHandoffPhase.AWAITING_GUEST_FOREGROUND
        }
        runOnUiThread {
            if (splashState !is GuestLaunchSplashState.Failed) {
                splashState = GuestLaunchSplashState.Launching(message)
            }
        }
    }

    private suspend fun awaitGuestForegroundHandoff(request: GuestLaunchRequest) {
        handoffPhase.value = SplashHandoffPhase.AWAITING_GUEST_FOREGROUND
        withContext(Dispatchers.Main.immediate) {
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !isFinishing) {
                handoffPhase.value = SplashHandoffPhase.FINISHED_OR_FAILED
                finishWithFade()
                return@withContext
            }
        }
        if (handoffPhase.value == SplashHandoffPhase.FINISHED_OR_FAILED || isFinishing) return

        delay(HANDOFF_TIMEOUT_MS)
        if (!isFinishing && handoffPhase.value == SplashHandoffPhase.AWAITING_GUEST_FOREGROUND) {
            handoffPhase.value = SplashHandoffPhase.FINISHED_OR_FAILED
            splashState = GuestLaunchSplashState.Failed(
                EngineError.Process(
                    slotIndex = null,
                    packageName = request.packageName,
                    code = CODE_LAUNCH_TIMEOUT,
                    message = "应用进入前台超时，可能已在后台异常退出，请关闭后重试或前往诊断页查看日志。",
                    context = mapOf("userId" to request.userId.toString()),
                ),
            )
        }
    }

    private fun finishWithFade() {
        if (!isFinishing) {
            finish()
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, android.R.anim.fade_in, android.R.anim.fade_out)
        }
    }

    companion object {
        private const val TAG = "GuestLaunchSplash"
        const val PHASE_PREPARING = "正在初始化沙盒环境..."
        const val PHASE_PREWARMING = "正在预加载应用与模块..."
        const val PHASE_STARTING = "即将进入应用..."
        const val CODE_LAUNCH_TIMEOUT = "ENG_PROC_TIMEOUT"
        const val HANDOFF_TIMEOUT_MS = 18_000L

        fun stageToMessage(stage: LaunchStage): String = when (stage) {
            LaunchStage.PREPARING_ENVIRONMENT -> PHASE_PREPARING
            LaunchStage.PREWARMING_PROCESS -> PHASE_PREWARMING
            LaunchStage.STARTING_ACTIVITY -> PHASE_STARTING
        }

        fun createIntent(
            context: Context,
            packageName: String,
            userId: Int,
            appLabel: String,
            displayAlias: String? = null,
            iconPath: String? = null,
        ): Intent = Intent(context, GuestLaunchSplashActivity::class.java).apply {
            putExtra(SandboxShortcutPinHelper.EXTRA_PACKAGE_NAME, packageName)
            putExtra(SandboxShortcutPinHelper.EXTRA_USER_ID, userId)
            putExtra(SandboxShortcutPinHelper.EXTRA_APP_LABEL, appLabel)
            putExtra(SandboxShortcutPinHelper.EXTRA_DISPLAY_ALIAS, displayAlias)
            putExtra(SandboxShortcutPinHelper.EXTRA_ICON_PATH, iconPath)
        }

        fun parseLaunchRequest(intent: Intent?): GuestLaunchRequest? = intent?.let {
            parseLaunchRequest(
                packageName = it.getStringExtra(SandboxShortcutPinHelper.EXTRA_PACKAGE_NAME),
                userId = it.getIntExtra(SandboxShortcutPinHelper.EXTRA_USER_ID, VirtualApp.DEFAULT_USER_ID),
                appLabel = it.getStringExtra(SandboxShortcutPinHelper.EXTRA_APP_LABEL),
                displayAlias = it.getStringExtra(SandboxShortcutPinHelper.EXTRA_DISPLAY_ALIAS),
                iconPath = it.getStringExtra(SandboxShortcutPinHelper.EXTRA_ICON_PATH),
            )
        }

        fun parseLaunchRequest(
            packageName: String?,
            userId: Int,
            appLabel: String? = null,
            displayAlias: String? = null,
            iconPath: String? = null,
        ): GuestLaunchRequest? {
            val normalizedPackage = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (userId < VirtualApp.DEFAULT_USER_ID) return null
            return GuestLaunchRequest(
                packageName = normalizedPackage,
                userId = userId,
                appLabel = appLabel?.trim().orEmpty(),
                displayAlias = displayAlias?.trim()?.takeIf { it.isNotEmpty() },
                iconPath = iconPath?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

        private fun resolveDarkTheme(themeMode: ThemeMode, isSystemInDarkTheme: Boolean): Boolean = when (themeMode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    }
}
