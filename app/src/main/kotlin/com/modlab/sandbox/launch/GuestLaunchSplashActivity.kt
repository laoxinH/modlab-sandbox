package com.modlab.sandbox.launch

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.diagnostics.CrashLogViewerActivity
import com.modlab.sandbox.engine.api.EngineDiagnosticsProvider
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.shortcut.SandboxShortcutPinHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

internal class IdempotentFinishGuard {
    private val finished = AtomicBoolean(false)

    fun tryMarkFinishing(isAlreadyFinishing: Boolean = false): Boolean =
        !isAlreadyFinishing && finished.compareAndSet(false, true)

    fun reset() {
        finished.set(false)
    }

    fun hasRequestedFinish(): Boolean = finished.get()
}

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
    lateinit var diagnosticsProvider: EngineDiagnosticsProvider

    @Inject
    lateinit var userPreferencesRepository: UserPreferencesRepository

    @Inject
    lateinit var logger: ModLabLogger

    private var activeRequest by mutableStateOf<GuestLaunchRequest?>(null)
    private var splashState by mutableStateOf<GuestLaunchSplashState>(
        GuestLaunchSplashState.Launching(PHASE_PREPARING, LaunchStage.PREPARING_ENVIRONMENT.progress),
    )
    private var isExportingLog by mutableStateOf(false)
    private var logExportFeedback by mutableStateOf<String?>(null)
    private var pendingReportText: String? = null
    private val handoffPhase = MutableStateFlow(SplashHandoffPhase.PREWARMING)
    private val finishGuard = IdempotentFinishGuard()
    private var highestProgress: Float = 0f

    private val saveLogLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument(MIME_TEXT_PLAIN),
    ) { uri: Uri? ->
        val report = pendingReportText
        pendingReportText = null
        if (uri != null && report != null) {
            writeReportToUriAsync(uri, report)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialRequest = parseLaunchRequest(intent)
        if (initialRequest == null) {
            logger.w(TAG, "Refusing to show launch splash for missing or invalid request")
            if (finishGuard.tryMarkFinishing(isFinishing)) {
                finish()
            }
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
                    isExportingLog = isExportingLog,
                    logExportFeedback = logExportFeedback,
                    onViewCrashLog = { openCrashLogViewer(request) },
                    onExportLaunchLog = { exportCrashLogForRequest(request, share = false) },
                    onShareLaunchLog = { exportCrashLogForRequest(request, share = true) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextRequest = parseLaunchRequest(intent) ?: return
        if (!isFinishing) {
            finishGuard.reset()
        }
        handoffPhase.value = SplashHandoffPhase.PREWARMING
        highestProgress = 0f
        splashState = GuestLaunchSplashState.Launching(PHASE_PREPARING, LaunchStage.PREPARING_ENVIRONMENT.progress)
        activeRequest = nextRequest
    }

    override fun onStop() {
        super.onStop()
        if (handoffPhase.value == SplashHandoffPhase.AWAITING_GUEST_FOREGROUND && !isFinishing) {
            handoffPhase.value = SplashHandoffPhase.FINISHED_OR_FAILED
            finishWithFade()
        }
    }

    private suspend fun executeGuestLaunch(request: GuestLaunchRequest) = coroutineScope {
        handoffPhase.value = SplashHandoffPhase.PREWARMING
        highestProgress = 0f
        splashState = GuestLaunchSplashState.Launching(PHASE_PREPARING, LaunchStage.PREPARING_ENVIRONMENT.progress)

        val progressJob = launch(Dispatchers.Default) {
            sandboxAppController.observeLaunchProgress(request.packageName, request.userId)
                .catch { cause -> if (cause is CancellationException) throw cause }
                .collect { stage -> onLaunchStageChanged(stage) }
        }
        try {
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
        } finally {
            progressJob.cancel()
        }
    }

    private fun onLaunchStageChanged(stage: LaunchStage) {
        val message = stageToMessage(stage)
        if (stage == LaunchStage.STARTING_ACTIVITY) {
            handoffPhase.value = SplashHandoffPhase.AWAITING_GUEST_FOREGROUND
        }
        runOnUiThread {
            if (stage == LaunchStage.FIRST_FRAME_RENDERED) {
                handoffPhase.value = SplashHandoffPhase.FINISHED_OR_FAILED
                finishWithFade()
                return@runOnUiThread
            }
            if (splashState !is GuestLaunchSplashState.Failed && stage.progress >= highestProgress) {
                highestProgress = stage.progress
                splashState = GuestLaunchSplashState.Launching(message, stage.progress)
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
        if (!finishGuard.tryMarkFinishing(isAlreadyFinishing = isFinishing)) return
        finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, android.R.anim.fade_in, android.R.anim.fade_out)
    }

    private fun openCrashLogViewer(request: GuestLaunchRequest) {
        startActivity(
            CrashLogViewerActivity.createIntent(
                context = this,
                packageName = request.packageName,
                userId = request.userId,
                appLabel = request.displayName,
            ),
        )
    }

    private fun exportCrashLogForRequest(request: GuestLaunchRequest, share: Boolean) {
        if (isExportingLog) return
        isExportingLog = true
        logExportFeedback = null
        lifecycleScope.launch(Dispatchers.Main) {
            val result = withContext(Dispatchers.IO) {
                diagnosticsProvider.exportLaunchCrashReport(request.packageName, request.userId)
            }
            isExportingLog = false
            when (result) {
                is AppResult.Success -> if (share) {
                    shareLogText(request.packageName, result.data)
                } else {
                    pendingReportText = result.data
                    val ts = LOG_FILE_TS_FORMATTER.format(Instant.now())
                    val safePkg = request.packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    runCatching { saveLogLauncher.launch("modlab-crash-$safePkg-$ts.txt") }
                        .onFailure {
                            pendingReportText = null
                            logExportFeedback = "无法打开系统文件保存器"
                        }
                }

                is AppResult.Failure -> logExportFeedback = "导出日志失败：${result.error.message}"
            }
        }
    }

    private fun writeReportToUriAsync(uri: Uri, report: String) {
        lifecycleScope.launch(Dispatchers.Main) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(report.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("OutputStream unavailable")
                }.isSuccess
            }
            logExportFeedback = if (ok) "启动/闪退日志已保存，可发送给开发者排查" else "写入日志文件失败"
        }
    }

    private fun shareLogText(packageName: String, report: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = MIME_TEXT_PLAIN
            putExtra(Intent.EXTRA_SUBJECT, "ModLab Crash Log ($packageName)")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        runCatching { startActivity(Intent.createChooser(sendIntent, "分享启动/闪退日志")) }
            .onFailure { logExportFeedback = "未找到可用的分享应用" }
    }

    companion object {
        private const val TAG = "GuestLaunchSplash"
        private const val MIME_TEXT_PLAIN = "text/plain"
        private val LOG_FILE_TS_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)
        const val PHASE_PREPARING = "正在分配沙盒槽位..."
        const val PHASE_PREWARMING = "正在预热应用进程槽..."
        const val PHASE_MOUNTING_IO = "正在挂载隔离文件与系统代理..."
        const val PHASE_LOADING_XPOSED = "正在加载 Xposed 模块..."
        const val PHASE_INITIALIZING_APP = "正在初始化应用运行环境..."
        const val PHASE_STARTING = "正在启动应用首屏界面..."
        const val PHASE_FIRST_FRAME = "即将进入应用..."
        const val CODE_LAUNCH_TIMEOUT = "ENG_PROC_TIMEOUT"
        const val HANDOFF_TIMEOUT_MS = 18_000L

        fun stageToMessage(stage: LaunchStage): String = when (stage) {
            LaunchStage.PREPARING_ENVIRONMENT -> PHASE_PREPARING
            LaunchStage.PREWARMING_PROCESS -> PHASE_PREWARMING
            LaunchStage.MOUNTING_SANDBOX_IO -> PHASE_MOUNTING_IO
            LaunchStage.LOADING_XPOSED_MODULES -> PHASE_LOADING_XPOSED
            LaunchStage.INITIALIZING_APPLICATION -> PHASE_INITIALIZING_APP
            LaunchStage.STARTING_ACTIVITY -> PHASE_STARTING
            LaunchStage.FIRST_FRAME_RENDERED -> PHASE_FIRST_FRAME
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
