package com.modlab.sandbox.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabTermsContent
import com.modlab.sandbox.core.designsystem.components.ModLabTermsSectionList
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OnboardingScreen(
    onComplete: (enableDefaultPublicDirectories: Boolean) -> Unit,
    onDeclineAndExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var step by rememberSaveable { mutableIntStateOf(STEP_TERMS) }
    var termsAccepted by rememberSaveable { mutableStateOf(false) }
    var notificationsGranted by remember { mutableStateOf(isNotificationsGranted(context)) }
    var storageGranted by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    var askedNotificationOnce by rememberSaveable { mutableStateOf(false) }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsGranted = granted || isNotificationsGranted(context)
        askedNotificationOnce = true
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsGranted = isNotificationsGranted(context)
                storageGranted = Environment.isExternalStorageManager()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val motionScheme = MaterialTheme.motionScheme
    val reducedMotion = LocalModLabReducedMotion.current

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = ModLabSpacing.Medium, vertical = ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            OnboardingStepHeader(step = step)
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    ModLabMotion.stepSlideTransform(
                        motionScheme = motionScheme,
                        reducedMotion = reducedMotion,
                        forward = targetState > initialState,
                    )
                },
                modifier = Modifier.weight(1f),
                label = "OnboardingStepContent",
            ) { currentStep ->
                if (currentStep == STEP_TERMS) {
                    TermsStepContent(
                        accepted = termsAccepted,
                        onAcceptedChange = { termsAccepted = it },
                    )
                } else {
                    PermissionsStepContent(
                        notificationsGranted = notificationsGranted,
                        storageGranted = storageGranted,
                        onRequestNotifications = {
                            if (askedNotificationOnce && !notificationsGranted) {
                                openNotificationSettings(context)
                            } else {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onRequestStorage = { openAllFilesAccessSettings(context) },
                    )
                }
            }
            OnboardingBottomBar(
                step = step,
                termsAccepted = termsAccepted,
                onDeclineAndExit = onDeclineAndExit,
                onAdvanceToPermissions = { step = STEP_PERMISSIONS },
                onBackToTerms = { step = STEP_TERMS },
                onFinish = { onComplete(storageGranted) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OnboardingStepHeader(step: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OnboardingAppIcon()
            Column {
                Text(
                    text = "欢迎使用 ModLab Sandbox",
                    style = MaterialTheme.typography.titleMediumEmphasized,
                )
                Text(
                    text = if (step == STEP_TERMS) "第一步 · 阅读并同意条款" else "第二步 · 配置推荐权限",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        ModLabTonePill(
            text = "步骤 $step / $TOTAL_STEPS",
            tone = ModLabIconTone.PRIMARY,
        )
    }
}

@Composable
private fun OnboardingAppIcon() {
    val context = LocalContext.current
    val iconBitmap = remember(context) {
        runCatching {
            context.packageManager.getApplicationIcon(context.packageName)
                .toBitmap(width = ICON_PX, height = ICON_PX)
                .asImageBitmap()
        }.getOrNull()
    }
    if (iconBitmap != null) {
        Image(
            bitmap = iconBitmap,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TermsStepContent(accepted: Boolean, onAcceptedChange: (Boolean) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
            Text(
                text = ModLabTermsContent.HEADER_TITLE,
                style = MaterialTheme.typography.headlineSmallEmphasized,
            )
            Text(
                text = ModLabTermsContent.HEADER_SUBTITLE,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ModLabTermsSectionList()
        Surface(
            onClick = { onAcceptedChange(!accepted) },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ModLabSpacing.Small, vertical = ModLabSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            ) {
                Checkbox(
                    checked = accepted,
                    onCheckedChange = onAcceptedChange,
                )
                Text(
                    text = "我已阅读并同意上述用户条款与隐私免责声明",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(modifier = Modifier.height(ModLabSpacing.Small))
    }
}

@Composable
private fun OnboardingBottomBar(
    step: Int,
    termsAccepted: Boolean,
    onDeclineAndExit: () -> Unit,
    onAdvanceToPermissions: () -> Unit,
    onBackToTerms: () -> Unit,
    onFinish: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        if (step == STEP_TERMS) {
            OutlinedButton(onClick = onDeclineAndExit, modifier = Modifier.weight(1f)) {
                Text(text = "退出应用")
            }
            Button(
                onClick = onAdvanceToPermissions,
                enabled = termsAccepted,
                modifier = Modifier.weight(1f),
            ) {
                Text(text = "同意并继续")
            }
        } else {
            OutlinedButton(onClick = onBackToTerms, modifier = Modifier.weight(1f)) {
                Text(text = "上一步")
            }
            Button(onClick = onFinish, modifier = Modifier.weight(1f)) {
                Text(text = "进入 ModLab")
            }
        }
    }
}

private fun isNotificationsGranted(context: Context): Boolean = ContextCompat.checkSelfPermission(
    context,
    Manifest.permission.POST_NOTIFICATIONS,
) == PackageManager.PERMISSION_GRANTED

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun openAllFilesAccessSettings(context: Context) {
    val packageIntent = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(packageIntent) }.onFailure {
        val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(fallback) }
    }
}

private const val STEP_TERMS = 1
private const val STEP_PERMISSIONS = 2
private const val TOTAL_STEPS = 2
private const val ICON_PX = 128
