package com.modlab.sandbox.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.EngineDiagnosticsProvider
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/**
 * Dedicated M3 Expressive viewer Activity for inspecting, copying, exporting (`.txt` via SAF),
 * and sharing full-lifecycle guest launch & crash diagnostic logs.
 */
@AndroidEntryPoint
class CrashLogViewerActivity : ComponentActivity() {
    @Inject
    lateinit var diagnosticsProvider: EngineDiagnosticsProvider

    @Inject
    lateinit var userPreferencesRepository: UserPreferencesRepository

    private var uiState by mutableStateOf<CrashLogViewerUiState>(CrashLogViewerUiState.Loading)
    private var snackbarMessage by mutableStateOf<String?>(null)
    private var pendingSaveText: String? = null
    private var targetPackageName: String? = null
    private var targetUserId: Int? = null
    private var targetAppLabel: String? = null

    private val saveDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument(MIME_TEXT_PLAIN),
    ) { uri: Uri? ->
        val content = pendingSaveText
        pendingSaveText = null
        if (uri != null && content != null) {
            writeReportToUri(uri, content)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        targetPackageName = intent.getStringExtra(EXTRA_PACKAGE_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        targetUserId = if (intent.hasExtra(EXTRA_USER_ID)) {
            intent.getIntExtra(EXTRA_USER_ID, VirtualApp.DEFAULT_USER_ID)
        } else {
            null
        }
        targetAppLabel = intent.getStringExtra(EXTRA_APP_LABEL)?.trim()?.takeIf { it.isNotEmpty() }
        enableEdgeToEdge()
        loadReport()
        setContent {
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
            val snackbarHostState = remember { SnackbarHostState() }
            DisposableEffect(darkTheme) {
                val barStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                onDispose {}
            }
            LaunchedEffect(snackbarMessage) {
                val msg = snackbarMessage ?: return@LaunchedEffect
                snackbarHostState.showSnackbar(msg)
                snackbarMessage = null
            }
            ModLabTheme(darkTheme = darkTheme, dynamicColor = preferences.dynamicColorEnabled) {
                CrashLogViewerScreen(
                    title = "崩溃与启动日志",
                    subtitle = buildSubtitle(),
                    uiState = uiState,
                    snackbarHostState = snackbarHostState,
                    onBack = ::finish,
                    onRefresh = ::loadReport,
                    onExport = ::launchSafExport,
                    onShare = ::shareReport,
                    onCopy = ::copyReport,
                )
            }
        }
    }

    private fun buildSubtitle(): String {
        val pkg = targetPackageName ?: return "全局沙盒运行日志"
        val label = targetAppLabel
        return if (label != null && label != pkg) "$label · $pkg" else pkg
    }

    private fun loadReport() {
        uiState = CrashLogViewerUiState.Loading
        lifecycleScope.launch(Dispatchers.Main) {
            val result = withContext(Dispatchers.IO) {
                diagnosticsProvider.exportLaunchCrashReport(targetPackageName, targetUserId)
            }
            uiState = when (result) {
                is AppResult.Success -> {
                    val raw = result.data
                    val sections = withContext(Dispatchers.Default) { CrashLogSectionParser.parse(raw) }
                    CrashLogViewerUiState.Ready(
                        rawReport = raw,
                        sections = sections,
                        lines = raw.lines(),
                    )
                }

                is AppResult.Failure -> CrashLogViewerUiState.Error(result.error.message)
            }
        }
    }

    private fun launchSafExport(report: String) {
        pendingSaveText = report
        val ts = FILE_TS_FORMATTER.format(Instant.now())
        val safePkg = targetPackageName?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: "sandbox"
        runCatching { saveDocumentLauncher.launch("modlab-crash-$safePkg-$ts.txt") }
            .onFailure {
                pendingSaveText = null
                snackbarMessage = "无法打开系统文件保存选择器"
            }
    }

    private fun writeReportToUri(uri: Uri, content: String) {
        lifecycleScope.launch(Dispatchers.Main) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("OutputStream unavailable")
                }.isSuccess
            }
            snackbarMessage = if (ok) "启动与崩溃日志已保存" else "写入日志文件失败"
        }
    }

    private fun shareReport(report: String) {
        val subjectPkg = targetPackageName ?: "ModLab Sandbox"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = MIME_TEXT_PLAIN
            putExtra(Intent.EXTRA_SUBJECT, "ModLab Crash Log ($subjectPkg)")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        runCatching { startActivity(Intent.createChooser(sendIntent, "分享启动/崩溃日志")) }
            .onFailure { snackbarMessage = "未找到可用的分享应用" }
    }

    private fun copyReport(report: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            snackbarMessage = "系统剪贴板不可用"
            return
        }
        runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText(CLIPBOARD_LABEL, report))
            snackbarMessage = "崩溃日志已复制到剪贴板"
        }.onFailure {
            snackbarMessage = "复制日志失败"
        }
    }

    companion object {
        private const val EXTRA_PACKAGE_NAME = "com.modlab.sandbox.extra.CRASH_LOG_PACKAGE"
        private const val EXTRA_USER_ID = "com.modlab.sandbox.extra.CRASH_LOG_USER_ID"
        private const val EXTRA_APP_LABEL = "com.modlab.sandbox.extra.CRASH_LOG_APP_LABEL"
        private const val MIME_TEXT_PLAIN = "text/plain"
        private const val CLIPBOARD_LABEL = "ModLab Crash Log"
        private val FILE_TS_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)

        fun createIntent(
            context: Context,
            packageName: String? = null,
            userId: Int? = null,
            appLabel: String? = null,
        ): Intent = Intent(context, CrashLogViewerActivity::class.java).apply {
            if (!packageName.isNullOrBlank()) putExtra(EXTRA_PACKAGE_NAME, packageName)
            if (userId != null) putExtra(EXTRA_USER_ID, userId)
            if (!appLabel.isNullOrBlank()) putExtra(EXTRA_APP_LABEL, appLabel)
        }

        private fun resolveDarkTheme(themeMode: ThemeMode, isSystemInDarkTheme: Boolean): Boolean = when (themeMode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    }
}
