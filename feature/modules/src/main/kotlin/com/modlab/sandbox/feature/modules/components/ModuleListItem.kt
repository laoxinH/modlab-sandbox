package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule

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
    onOpenLogs: () -> Unit = {},
) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onOpenScopes,
        enabled = !isBusy,
        modifier = modifier,
        leadingContent = {
            ModuleAppIcon(module = module)
        },
        overlineContent = {
            ModuleMetadataTags(
                source = module.source,
                apiVersion = module.apiVersion,
                scopeCount = scopeCount,
            )
        },
        supportingContent = {
            ModuleSupportingContent(
                packageName = module.packageName,
                versionName = module.versionName,
                isBusy = isBusy,
                onOpenLogs = onOpenLogs,
            )
        },
        trailingContent = {
            ModuleItemActions(
                isEnabled = module.isEnabled,
                isBusy = isBusy,
                onOpenScopes = onOpenScopes,
                onToggleEnabled = onToggleEnabled,
            )
        },
    ) {
        Text(
            text = module.name,
            style = MaterialTheme.typography.titleMediumEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ModuleMetadataTags(source: ModuleSource, apiVersion: Int, scopeCount: Int?) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val isHost = source == ModuleSource.HOST_INSTALLED
        MetadataPill(
            text = if (isHost) "宿主机已装" else "本地导入",
            containerColor = if (isHost) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.tertiaryContainer
            },
            contentColor = if (isHost) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onTertiaryContainer
            },
        )
        MetadataPill(
            text = "API $apiVersion",
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (scopeCount != null) {
            MetadataPill(
                text = "作用域 $scopeCount",
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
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
            modifier = Modifier.padding(
                horizontal = ModLabSpacing.Small,
                vertical = ModLabSpacing.ExtraSmall,
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModuleItemActions(
    isEnabled: Boolean,
    isBusy: Boolean,
    onOpenScopes: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalIconButton(
            onClick = onOpenScopes,
            enabled = !isBusy,
        ) {
            Icon(
                imageVector = ModLabIcons.Tune,
                contentDescription = "配置目标应用作用域",
            )
        }
        FilledTonalToggleButton(
            checked = isEnabled,
            onCheckedChange = onToggleEnabled,
            enabled = !isBusy,
        ) {
            if (isBusy) {
                CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
            } else {
                Icon(
                    imageVector = if (isEnabled) ModLabIcons.Check else ModLabIcons.PowerSettingsNew,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    text = if (isEnabled) "启用" else "停用",
                    style = MaterialTheme.typography.labelLargeEmphasized,
                )
            }
        }
    }
}

@Composable
private fun ModuleSupportingContent(
    packageName: String,
    versionName: String,
    isBusy: Boolean,
    onOpenLogs: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
        Text(
            text = "$packageName · v$versionName",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        AssistChip(
            onClick = onOpenLogs,
            enabled = !isBusy,
            label = {
                Text(
                    text = "查看日志",
                    style = MaterialTheme.typography.labelMedium,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = ModLabIcons.Terminal,
                    contentDescription = null,
                    modifier = Modifier.size(AssistChipDefaults.IconSize),
                )
            },
        )
    }
}
