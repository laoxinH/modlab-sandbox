package com.modlab.sandbox.feature.modules.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule

private const val ENABLED_BADGE_CORNER_PERCENT = 50
private const val DISABLED_BADGE_CORNER_PERCENT = 26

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
) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onOpenScopes,
        enabled = !isBusy,
        modifier = modifier,
        leadingContent = {
            ModuleLeadingBadge(source = module.source, isEnabled = module.isEnabled)
        },
        overlineContent = {
            ModuleMetadataTags(
                source = module.source,
                apiVersion = module.apiVersion,
                scopeCount = scopeCount,
            )
        },
        supportingContent = {
            Text(
                text = "${module.packageName} · v${module.versionName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModuleLeadingBadge(source: ModuleSource, isEnabled: Boolean) {
    val cornerPercent by animateIntAsState(
        targetValue = if (isEnabled) ENABLED_BADGE_CORNER_PERCENT else DISABLED_BADGE_CORNER_PERCENT,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "module_badge_shape",
    )
    val containerColor by animateColorAsState(
        targetValue = if (isEnabled) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "module_badge_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isEnabled) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "module_badge_fg",
    )
    Surface(
        shape = RoundedCornerShape(percent = cornerPercent),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Icon(
            imageVector = when (source) {
                ModuleSource.HOST_INSTALLED -> Icons.Rounded.PhoneAndroid
                ModuleSource.LOCAL_IMPORTED -> Icons.Rounded.FolderZip
            },
            contentDescription = null,
            modifier = Modifier.padding(ModLabSpacing.Small),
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
                imageVector = Icons.Rounded.Tune,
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
                    imageVector = if (isEnabled) Icons.Rounded.Check else Icons.Rounded.PowerSettingsNew,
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
