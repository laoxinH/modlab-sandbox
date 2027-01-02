package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabExpressiveSwitch
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ModuleDiscoveryFailure
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.feature.modules.ModuleScopeBadgeKind
import com.modlab.sandbox.feature.modules.ModulesScopeStateReducer

/**
 * Three-layer full-width M3 Expressive module card designed to prevent text overflow/wrapping on
 * narrow screens (360dp) and large font scales (1.3x+):
 * 1. Top primary row: app icon + full-width title/package/version + single compact Switch
 * 2. Full-width metadata tag row: single-line FlowRow pills (source, API, scope, sandbox hint)
 * 3. Full-width bottom action bar: uniform single-line chips (作用域 / 管理页 / 日志 / 导入沙盒)
 */
@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModuleListItem(
    module: XposedModule,
    index: Int,
    count: Int,
    isBusy: Boolean,
    scopeCount: Int?,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenScopes: () -> Unit,
    modifier: Modifier = Modifier,
    isInstalledInSandbox: Boolean = false,
    discoveryFailure: ModuleDiscoveryFailure? = null,
    onInspectFailure: (ModuleDiscoveryFailure) -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenCompat: () -> Unit = {},
    onRemoveLocalModule: () -> Unit = {},
) {
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val cardColor = if (module.isEnabled) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    Surface(
        onClick = onOpenScopes,
        enabled = !isBusy,
        shape = shapes.shape,
        color = cardColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            ModuleCardHeaderRow(
                module = module,
                isBusy = isBusy,
                onToggleEnabled = onToggleEnabled,
            )
            ModuleMetadataRow(
                module = module,
                isInstalledInSandbox = isInstalledInSandbox,
                scopeCount = scopeCount,
                discoveryFailure = discoveryFailure,
                onInspectFailure = onInspectFailure,
            )
            ModuleActionBar(
                hasSettingsEntry = !module.settingsActivityClassName.isNullOrBlank(),
                hasCompatActive = module.isSandboxSameUidHosted ||
                    module.advertiseSystemCapCompat ||
                    (isInstalledInSandbox && !module.isSandboxSameUidHosted),
                isLocalImported = module.source == ModuleSource.LOCAL_IMPORTED,
                isBusy = isBusy,
                onOpenScopes = onOpenScopes,
                onOpenSettings = onOpenSettings,
                onOpenLogs = onOpenLogs,
                onOpenCompat = onOpenCompat,
                onRemoveLocalModule = onRemoveLocalModule,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModuleCardHeaderRow(module: XposedModule, isBusy: Boolean, onToggleEnabled: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModuleAppIcon(module = module)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        ) {
            Text(
                text = module.name,
                style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "v${module.versionName} · ${module.packageName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isBusy) {
            CircularProgressIndicator(modifier = Modifier.size(ModLabSpacing.Large))
        } else {
            ModLabExpressiveSwitch(
                checked = module.isEnabled,
                onCheckedChange = onToggleEnabled,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModuleMetadataRow(
    module: XposedModule,
    isInstalledInSandbox: Boolean,
    scopeCount: Int?,
    discoveryFailure: ModuleDiscoveryFailure?,
    onInspectFailure: (ModuleDiscoveryFailure) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
    ) {
        val (sourceLabel, sourceBg, sourceFg) = resolveSourceBadgeStyle(
            module = module,
            isInstalledInSandbox = isInstalledInSandbox,
        )
        MetadataPill(text = sourceLabel, containerColor = sourceBg, contentColor = sourceFg)
        val (apiLabel, apiBg, apiFg) = if (module.isLegacyApi) {
            Triple(
                "旧版 API 82–93",
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer,
            )
        } else {
            Triple(
                "API ${module.apiVersion}",
                MaterialTheme.colorScheme.surfaceContainerHigh,
                MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        MetadataPill(
            text = apiLabel,
            containerColor = apiBg,
            contentColor = apiFg,
        )
        val scopeBadge = ModulesScopeStateReducer.resolveScopeBadge(module, scopeCount)
        val (scopeBg, scopeFg) = when (scopeBadge.kind) {
            ModuleScopeBadgeKind.EXPLICIT ->
                MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer

            ModuleScopeBadgeKind.DEFAULT_FALLBACK ->
                MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer

            ModuleScopeBadgeKind.NONE ->
                MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
        }
        MetadataPill(
            text = scopeBadge.label,
            containerColor = scopeBg,
            contentColor = scopeFg,
        )
        if (module.advertiseSystemCapCompat) {
            MetadataPill(
                text = "能力兼容",
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        if (discoveryFailure != null) {
            ClickableMetadataPill(
                text = "解析异常 · 查看",
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                onClick = { onInspectFailure(discoveryFailure) },
            )
        }
    }
}

@Composable
private fun resolveSourceBadgeStyle(module: XposedModule, isInstalledInSandbox: Boolean): Triple<String, Color, Color> =
    when {
        module.isSandboxSameUidHosted && isInstalledInSandbox -> Triple(
            "沙盒托管 · 同 UID",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )

        module.isSandboxSameUidHosted -> Triple(
            "沙盒托管 · 待部署",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )

        module.source == ModuleSource.HOST_INSTALLED && isInstalledInSandbox -> Triple(
            "本机 · 含残留副本",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )

        module.source == ModuleSource.HOST_INSTALLED -> Triple(
            "本机直连",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )

        else -> Triple(
            "本地导入",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }

@Composable
private fun MetadataPill(text: String, containerColor: Color, contentColor: Color) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = ModLabSpacing.Small,
                vertical = ModLabSpacing.ExtraSmall,
            ),
        )
    }
}

@Composable
private fun ClickableMetadataPill(text: String, containerColor: Color, contentColor: Color, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraSmall,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = ModLabSpacing.Small,
                vertical = ModLabSpacing.ExtraSmall,
            ),
        )
    }
}

@Suppress("LongParameterList")
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModuleActionBar(
    hasSettingsEntry: Boolean,
    hasCompatActive: Boolean,
    isLocalImported: Boolean,
    isBusy: Boolean,
    onOpenScopes: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenCompat: () -> Unit,
    onRemoveLocalModule: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
    ) {
        ModuleActionChip(
            label = "作用域",
            icon = ModLabIcons.Tune,
            enabled = !isBusy,
            onClick = onOpenScopes,
        )
        if (hasSettingsEntry) {
            ModuleActionChip(
                label = "管理页",
                icon = ModLabIcons.OpenInNew,
                enabled = !isBusy,
                onClick = onOpenSettings,
            )
        }
        ModuleActionChip(
            label = "日志",
            icon = ModLabIcons.Terminal,
            enabled = !isBusy,
            onClick = onOpenLogs,
        )
        ModuleActionChip(
            label = "兼容",
            icon = ModLabIcons.NavSettingsOutlined,
            enabled = !isBusy,
            emphasized = hasCompatActive,
            onClick = onOpenCompat,
        )
        if (isLocalImported) {
            ModuleActionChip(
                label = "移除",
                icon = ModLabIcons.Delete,
                enabled = !isBusy,
                destructive = true,
                onClick = onRemoveLocalModule,
            )
        }
    }
}

@Composable
private fun ModuleActionChip(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    emphasized: Boolean = false,
    destructive: Boolean = false,
) {
    val colors = when {
        destructive -> AssistChipDefaults.assistChipColors(
            labelColor = MaterialTheme.colorScheme.error,
            leadingIconContentColor = MaterialTheme.colorScheme.error,
        )

        emphasized -> AssistChipDefaults.assistChipColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
            leadingIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )

        else -> AssistChipDefaults.assistChipColors()
    }
    AssistChip(
        onClick = onClick,
        enabled = enabled,
        colors = colors,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
    )
}
