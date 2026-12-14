package com.modlab.sandbox.launch

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.common.icon.SandboxIconBadgeRenderer
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GuestLaunchSplashScreen(
    request: GuestLaunchRequest,
    badgePolicy: IconBadgePolicy,
    splashState: GuestLaunchSplashState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    isExportingLog: Boolean = false,
    logExportFeedback: String? = null,
    onViewCrashLog: () -> Unit = {},
    onExportLaunchLog: () -> Unit = {},
    onShareLaunchLog: () -> Unit = {},
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(ModLabSpacing.Large)) {
            Column(
                modifier = Modifier.align(Alignment.Center).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
            ) {
                SplashAppIcon(request = request, badgePolicy = badgePolicy)
                Text(
                    text = request.displayName,
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                request.cloneBadgeLabel?.let { cloneBadge ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            text = cloneBadge,
                            style = MaterialTheme.typography.labelLargeEmphasized,
                            modifier = Modifier.padding(ModLabSpacing.Medium, ModLabSpacing.ExtraSmall),
                        )
                    }
                }
                SplashStatusContent(
                    splashState = splashState,
                    isExportingLog = isExportingLog,
                    logExportFeedback = logExportFeedback,
                    onViewCrashLog = onViewCrashLog,
                    onExportLaunchLog = onExportLaunchLog,
                    onShareLaunchLog = onShareLaunchLog,
                    onClose = onClose,
                )
            }
            Row(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = ModLabSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                Icon(
                    imageVector = ModLabIcons.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(ModLabSpacing.Medium),
                )
                Text(
                    text = "ModLab 隔离沙盒",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SplashAppIcon(request: GuestLaunchRequest, badgePolicy: IconBadgePolicy) {
    var entered by remember(request.packageName, request.userId) { mutableStateOf(false) }
    LaunchedEffect(request.packageName, request.userId) { entered = true }

    val scale by animateFloatAsState(
        targetValue = if (entered) 1f else ICON_INITIAL_SCALE,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "splash_icon_scale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "splash_icon_alpha",
    )
    val iconSizePx = SandboxIconBadgeRenderer.DEFAULT_OUTPUT_SIZE_PX
    val cached = remember(request.iconPath, badgePolicy) {
        request.iconPath?.let { SandboxIconMemoryCache.shared.get(it, badgePolicy, iconSizePx) }
    }
    val bitmap by produceState<Bitmap?>(initialValue = cached, key1 = request.iconPath, key2 = badgePolicy) {
        if (value == null && !request.iconPath.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) {
                SandboxIconMemoryCache.shared.getOrLoad(request.iconPath, badgePolicy, iconSizePx)
            }
        }
    }
    Surface(
        modifier = Modifier.size(ModLabSpacing.Large * ICON_SIZE_MULTIPLIER).graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
        },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        tonalElevation = ModLabSpacing.ExtraSmall,
    ) {
        val loadedBitmap = bitmap
        if (loadedBitmap != null) {
            Image(
                bitmap = loadedBitmap.asImageBitmap(),
                contentDescription = request.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = request.monogramInitial, style = MaterialTheme.typography.headlineLargeEmphasized)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SplashStatusContent(
    splashState: GuestLaunchSplashState,
    isExportingLog: Boolean,
    logExportFeedback: String?,
    onViewCrashLog: () -> Unit,
    onExportLaunchLog: () -> Unit,
    onShareLaunchLog: () -> Unit,
    onClose: () -> Unit,
) {
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val targetProgress = (splashState as? GuestLaunchSplashState.Launching)?.progress ?: 0f
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress.coerceIn(0f, 1f),
        animationSpec = effectsSpec,
        label = "splash_launch_progress",
    )
    when (splashState) {
        is GuestLaunchSplashState.Launching -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ModLabSpacing.Small, start = ModLabSpacing.Large, end = ModLabSpacing.Large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            ContainedLoadingIndicator()
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier.fillMaxWidth(),
            )
            AnimatedContent(
                targetState = splashState.phaseMessage,
                transitionSpec = { fadeIn(effectsSpec) togetherWith fadeOut(effectsSpec) },
                label = "splash_stage_label",
            ) { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }

        is GuestLaunchSplashState.Failed -> SplashFailureActions(
            splashState = splashState,
            isExportingLog = isExportingLog,
            logExportFeedback = logExportFeedback,
            onViewCrashLog = onViewCrashLog,
            onExportLaunchLog = onExportLaunchLog,
            onShareLaunchLog = onShareLaunchLog,
            onClose = onClose,
        )
    }
}

@Composable
private fun SplashFailureActions(
    splashState: GuestLaunchSplashState.Failed,
    isExportingLog: Boolean,
    logExportFeedback: String?,
    onViewCrashLog: () -> Unit,
    onExportLaunchLog: () -> Unit,
    onShareLaunchLog: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = ModLabSpacing.Small),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        ModLabErrorBanner(error = splashState.error)
        Row(
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(onClick = onClose) { Text(text = "关闭") }
            Button(onClick = onViewCrashLog) {
                Icon(
                    imageVector = ModLabIcons.BugReport,
                    contentDescription = null,
                    modifier = Modifier.size(ModLabSpacing.Medium),
                )
                Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
                Text(text = "查看崩溃日志")
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onExportLaunchLog, enabled = !isExportingLog) {
                Icon(
                    imageVector = ModLabIcons.Download,
                    contentDescription = null,
                    modifier = Modifier.size(ModLabSpacing.Medium),
                )
                Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
                Text(text = if (isExportingLog) "导出中…" else "导出日志")
            }
            TextButton(onClick = onShareLaunchLog, enabled = !isExportingLog) {
                Icon(
                    imageVector = ModLabIcons.Share,
                    contentDescription = null,
                    modifier = Modifier.size(ModLabSpacing.Medium),
                )
                Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
                Text(text = "分享日志")
            }
        }
        if (!logExportFeedback.isNullOrBlank()) {
            Text(
                text = logExportFeedback,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private const val ICON_SIZE_MULTIPLIER = 4
private const val ICON_INITIAL_SCALE = 0.84f
