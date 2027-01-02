package com.modlab.sandbox.feature.settings.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.common.icon.SandboxIconBadgeRenderer
import com.modlab.sandbox.core.designsystem.components.ModLabSingleChoiceSegmentedRow
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle
import kotlin.math.roundToInt

/**
 * Live interactive sandbox badge preview + style (A / B / E) and corner position selectors
 * rendered 1:1 with [SandboxIconBadgeRenderer].
 */
@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SandboxIconBadgePreviewCard(
    policy: IconBadgePolicy,
    enabled: Boolean,
    index: Int,
    count: Int,
    onSelectStyle: (IconBadgeStyle) -> Unit,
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
                LiveBadgedAppIconPreview(policy = policy)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                ) {
                    Text(
                        text = "角标样式与位置 · 实时预览",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "${policy.style.displayName} · ${policy.style.summary}（${policy.position.displayName}）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                Text(
                    text = "角标样式",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ModLabSingleChoiceSegmentedRow(
                    items = IconBadgeStyle.entries,
                    selectedItem = policy.style,
                    labelProvider = { it.displayName },
                    enabled = enabled,
                    onSelect = onSelectStyle,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                Text(
                    text = "角标位置",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ModLabSingleChoiceSegmentedRow(
                    items = IconBadgePosition.entries,
                    selectedItem = policy.position,
                    labelProvider = { it.displayName },
                    enabled = enabled,
                    onSelect = onSelectPosition,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LiveBadgedAppIconPreview(policy: IconBadgePolicy) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val motionScheme = MaterialTheme.motionScheme
    val reducedMotion = LocalModLabReducedMotion.current
    AnimatedContent(
        targetState = policy,
        transitionSpec = { ModLabMotion.contentSwapTransform(motionScheme, reducedMotion) },
        label = "IconBadgePreviewPolicy",
    ) { targetPolicy ->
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
                    tint = onPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
            if (targetPolicy.enabled) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val sizePx = size.minDimension.roundToInt().coerceAtLeast(1)
                    val bounds = SandboxIconBadgeRenderer.computeBadgeBounds(sizePx, targetPolicy.position)
                    drawIntoCanvas { canvas ->
                        SandboxIconBadgeRenderer.drawBadge(canvas.nativeCanvas, bounds, targetPolicy.style)
                    }
                }
            }
        }
    }
}

private val PREVIEW_CONTAINER_SIZE = 60.dp
private val PREVIEW_ICON_SIZE = 52.dp
