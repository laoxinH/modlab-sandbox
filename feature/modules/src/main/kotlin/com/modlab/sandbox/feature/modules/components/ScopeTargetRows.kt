package com.modlab.sandbox.feature.modules.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.modules.ScopeTargetKey

private const val SELECTED_INDICATOR_CORNER_PERCENT = 50
private const val UNSELECTED_INDICATOR_CORNER_PERCENT = 24
private const val RECOMMENDED_ICON_SIZE_MULTIPLIER = 5

internal data class ScopeListSections(
    val hasRecommendedGroup: Boolean,
    val recommendedItems: List<RecommendedScopeItem>,
    val otherApps: List<VirtualApp>,
    val importedRecommendedKeys: Set<ScopeTargetKey>,
    val allRecommendedImportedSelected: Boolean,
)

internal sealed interface RecommendedScopeItem {
    val key: String

    data class Imported(val app: VirtualApp) : RecommendedScopeItem {
        override val key: String = "rec_app_${app.instanceKey}"
    }

    data class Unimported(val packageName: String) : RecommendedScopeItem {
        override val key: String = "rec_pkg_$packageName"
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ScopeAppTargetRow(
    app: VirtualApp,
    badgePolicy: IconBadgePolicy,
    index: Int,
    count: Int,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val reducedMotion = LocalModLabReducedMotion.current
    val indicatorCorner by animateIntAsState(
        targetValue = if (selected) SELECTED_INDICATOR_CORNER_PERCENT else UNSELECTED_INDICATOR_CORNER_PERCENT,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "scope_indicator_shape",
    )
    val indicatorBg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "scope_indicator_bg",
    )
    val indicatorFg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "scope_indicator_fg",
    )

    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onToggle,
        leadingContent = {
            ScopeTargetAppIcon(app = app, badgePolicy = badgePolicy)
        },
        supportingContent = {
            val instanceTag = if (app.isClone) {
                app.displayAlias ?: "分身 ${app.userId}"
            } else {
                "主应用"
            }
            Text(
                text = "$instanceTag · ${app.packageName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Surface(
                shape = RoundedCornerShape(percent = indicatorCorner),
                color = indicatorBg,
                contentColor = indicatorFg,
            ) {
                Icon(
                    imageVector = ModLabIcons.Check,
                    contentDescription = if (selected) "已选中" else "未选中",
                    modifier = Modifier.padding(ModLabSpacing.ExtraSmall),
                )
            }
        },
    ) {
        Text(
            text = app.displayTitle,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun UnimportedRecommendedScopeRow(packageName: String, index: Int, count: Int) {
    val shape = ListItemDefaults.segmentedShapes(index = index, count = count).shape
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape),
        colors = ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ),
        leadingContent = {
            Surface(
                modifier = Modifier.size(ModLabSpacing.Small * RECOMMENDED_ICON_SIZE_MULTIPLIER),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Icon(
                    imageVector = ModLabIcons.Apps,
                    contentDescription = null,
                    modifier = Modifier.padding(ModLabSpacing.Small),
                )
            }
        },
        headlineContent = {
            Text(
                text = packageName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Text(
                text = "尚未导入沙盒",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
            )
        },
        trailingContent = {
            ModLabTonePill(text = "未导入", tone = ModLabIconTone.NEUTRAL)
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ScopeGroupHeader(title: String, isPrimary: Boolean, trailingAction: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = ModLabSpacing.Small, bottom = ModLabSpacing.ExtraSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = if (isPrimary) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        trailingAction?.invoke()
    }
}
