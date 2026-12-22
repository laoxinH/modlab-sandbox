package com.modlab.sandbox.feature.settings.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabSingleChoiceSegmentedRow
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePosition

/**
 * Live interactive sandbox badge preview + 4-corner position selector embedded inside Group 1.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SandboxIconBadgePreviewCard(
    selectedPosition: IconBadgePosition,
    enabled: Boolean,
    index: Int,
    count: Int,
    onSelectPosition: (IconBadgePosition) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    Surface(
        shape = shapes.shape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiveBadgedAppIconPreview(position = selectedPosition)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                ) {
                    Text(
                        text = "角标位置 · 实时预览",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "当前位置：${selectedPosition.displayName}，点击下方按钮立即预览图标效果",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ModLabSingleChoiceSegmentedRow(
                items = IconBadgePosition.entries,
                selectedItem = selectedPosition,
                labelProvider = { it.displayName },
                enabled = enabled,
                onSelect = onSelectPosition,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LiveBadgedAppIconPreview(position: IconBadgePosition) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val motionScheme = MaterialTheme.motionScheme
    val reducedMotion = LocalModLabReducedMotion.current
    AnimatedContent(
        targetState = position,
        transitionSpec = { ModLabMotion.contentSwapTransform(motionScheme, reducedMotion) },
        label = "IconBadgePreviewPosition",
    ) { targetPosition ->
        val badgeAlignment = when (targetPosition) {
            IconBadgePosition.BOTTOM_END -> Alignment.BottomEnd
            IconBadgePosition.BOTTOM_START -> Alignment.BottomStart
        }
        Box(
            modifier = Modifier.size(PREVIEW_CONTAINER_SIZE),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(PREVIEW_ICON_SIZE)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.linearGradient(listOf(primary, tertiary))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ModLabIcons.Apps,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
            Box(
                modifier = Modifier
                    .align(badgeAlignment)
                    .size(PREVIEW_BADGE_SIZE)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .border(2.dp, MaterialTheme.colorScheme.surfaceContainerLowest, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ModLabIcons.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

private val PREVIEW_CONTAINER_SIZE = 56.dp
private val PREVIEW_ICON_SIZE = 48.dp
private val PREVIEW_BADGE_SIZE = 22.dp
