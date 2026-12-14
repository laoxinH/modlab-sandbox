package com.modlab.sandbox.installer

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.common.icon.SandboxIconBadgeRenderer
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.SandboxApkPreview
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SandboxPackageInstallScreen(
    uiState: SandboxInstallUiState,
    badgePolicy: IconBadgePolicy,
    onConfirmInstall: () -> Unit,
    onCancel: () -> Unit,
    onOpenInstalledApp: (VirtualApp) -> Unit,
    modifier: Modifier = Modifier,
) {
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(ModLabSpacing.Large)) {
            Card(
                modifier = Modifier.align(Alignment.Center).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                AnimatedContent(
                    targetState = uiState,
                    transitionSpec = { fadeIn(effectsSpec) togetherWith fadeOut(effectsSpec) },
                    label = "sandbox_install_state",
                ) { state ->
                    when (state) {
                        is SandboxInstallUiState.Loading -> LoadingCardBody()

                        is SandboxInstallUiState.ReadyToConfirm -> ConfirmCardBody(
                            preview = state.preview,
                            badgePolicy = badgePolicy,
                            onConfirmInstall = onConfirmInstall,
                            onCancel = onCancel,
                        )

                        is SandboxInstallUiState.Installing -> InstallingCardBody(
                            preview = state.preview,
                            badgePolicy = badgePolicy,
                        )

                        is SandboxInstallUiState.Completed -> CompletedCardBody(
                            app = state.app,
                            wasUpdate = state.wasUpdate,
                            badgePolicy = badgePolicy,
                            onOpenApp = { onOpenInstalledApp(state.app) },
                            onDone = onCancel,
                        )

                        is SandboxInstallUiState.Failed -> FailedCardBody(
                            error = state.error,
                            onClose = onCancel,
                        )
                    }
                }
            }
            InstallerFooterBadge(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = ModLabSpacing.Small),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LoadingCardBody() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(ModLabSpacing.Large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        ContainedLoadingIndicator()
        Text(
            text = "正在解析安装包信息...",
            style = MaterialTheme.typography.titleMediumEmphasized,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConfirmCardBody(
    preview: SandboxApkPreview,
    badgePolicy: IconBadgePolicy,
    onConfirmInstall: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(ModLabSpacing.Large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        InstallerAppIcon(iconPath = preview.effectiveIconPath, badgePolicy = badgePolicy)
        Text(
            text = if (preview.isUpdate) "更新沙盒内应用" else "安装应用到沙盒",
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = preview.displayTitle,
            style = MaterialTheme.typography.headlineSmallEmphasized,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = buildVersionSummary(preview),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (preview.isUpdate) {
            InfoPill(text = "更新将完整保留现有应用数据与账号登录状态")
        }
        ConfirmWarnings(preview = preview)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                Text(text = "取消")
            }
            Button(onClick = onConfirmInstall, modifier = Modifier.weight(1f)) {
                Text(text = if (preview.isUpdate) "立即更新" else "安装到沙盒")
            }
        }
    }
}

@Composable
private fun ConfirmWarnings(preview: SandboxApkPreview) {
    if (preview.isDowngrade) {
        WarningPill(text = "安装包版本低于当前版本，降级可能导致数据不兼容")
    }
    if (preview.signatureStatus == ApkSignatureStatus.MISMATCHED) {
        WarningPill(text = "新安装包签名与当前沙盒内版本不一致，请确认来源可信")
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun InstallingCardBody(preview: SandboxApkPreview, badgePolicy: IconBadgePolicy) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(ModLabSpacing.Large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        InstallerAppIcon(iconPath = preview.effectiveIconPath, badgePolicy = badgePolicy)
        ContainedLoadingIndicator()
        Text(
            text = if (preview.isUpdate) "正在安全更新 ${preview.displayTitle}..." else "正在安装 ${preview.displayTitle}...",
            style = MaterialTheme.typography.titleMediumEmphasized,
            textAlign = TextAlign.Center,
        )
        Text(
            text = if (preview.isUpdate) "正在替换安装包与原生库，现有数据保持完整" else "正在写入沙盒隔离目录并校验原生库",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CompletedCardBody(
    app: VirtualApp,
    wasUpdate: Boolean,
    badgePolicy: IconBadgePolicy,
    onOpenApp: () -> Unit,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(ModLabSpacing.Large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        InstallerAppIcon(iconPath = app.iconPath, badgePolicy = badgePolicy)
        Text(
            text = if (wasUpdate) "沙盒应用已更新" else "沙盒应用已安装",
            style = MaterialTheme.typography.headlineSmallEmphasized,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "${app.displayTitle} · v${app.versionName}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            OutlinedButton(onClick = onDone, modifier = Modifier.weight(1f)) {
                Text(text = "完成")
            }
            Button(onClick = onOpenApp, modifier = Modifier.weight(1f)) {
                Text(text = "打开应用")
            }
        }
    }
}

@Composable
private fun FailedCardBody(error: com.modlab.sandbox.core.error.ModLabError, onClose: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(ModLabSpacing.Large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        ModLabErrorBanner(error = error, modifier = Modifier.fillMaxWidth())
        FilledTonalButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
            Text(text = "关闭")
        }
    }
}

@Composable
private fun InstallerAppIcon(iconPath: String?, badgePolicy: IconBadgePolicy) {
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = iconPath, key2 = badgePolicy) {
        value = withContext(Dispatchers.IO) {
            SandboxIconMemoryCache.shared.getOrLoad(
                iconPath = iconPath,
                policy = badgePolicy,
                sizePx = SandboxIconBadgeRenderer.DEFAULT_OUTPUT_SIZE_PX,
            )
        }
    }
    Surface(
        modifier = Modifier.size(ModLabSpacing.Large * ICON_SIZE_MULTIPLIER),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            val loaded = bitmap
            if (loaded != null) {
                Image(
                    bitmap = loaded.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = ModLabIcons.Android,
                    contentDescription = null,
                    modifier = Modifier.size(ModLabSpacing.Large),
                )
            }
        }
    }
}

@Composable
private fun InfoPill(text: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(ModLabSpacing.Medium, ModLabSpacing.Small),
        )
    }
}

@Composable
private fun WarningPill(text: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(ModLabSpacing.Medium, ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Icon(
                imageVector = ModLabIcons.Warning,
                contentDescription = null,
                modifier = Modifier.size(ModLabSpacing.Medium),
            )
            Text(text = text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun InstallerFooterBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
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
            text = "ModLab 沙盒应用安装器",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val ICON_SIZE_MULTIPLIER = 3

internal fun buildVersionSummary(preview: SandboxApkPreview): String {
    val cloneSuffix = if (preview.isClone) " · 分身 #${preview.userId}" else ""
    return if (preview.isUpdate && !preview.installedVersionName.isNullOrBlank()) {
        "${preview.packageName}$cloneSuffix\nv${preview.installedVersionName} → v${preview.versionName}"
    } else {
        "${preview.packageName}$cloneSuffix\nv${preview.versionName}"
    }
}
