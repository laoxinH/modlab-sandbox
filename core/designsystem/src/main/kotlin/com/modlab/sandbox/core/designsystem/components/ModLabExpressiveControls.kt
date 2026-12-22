package com.modlab.sandbox.core.designsystem.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

@Composable
fun ModLabTonalIconBadge(
    icon: ImageVector,
    tone: ModLabIconTone = ModLabIconTone.PRIMARY,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val (container, content) = tone.toColors()
    Surface(
        modifier = modifier.size(TONAL_ICON_BADGE_SIZE),
        shape = CircleShape,
        color = container,
        contentColor = content,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(TONAL_ICON_GLYPH_SIZE),
            )
        }
    }
}

/** Standard M3 Expressive Switch with checkmark thumb used uniformly across the app. */
@Composable
fun ModLabExpressiveSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        thumbContent = if (checked) {
            {
                Icon(
                    imageVector = ModLabIcons.Check,
                    contentDescription = null,
                    modifier = Modifier.size(SwitchDefaults.IconSize),
                )
            }
        } else {
            null
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModLabSectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMediumEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(horizontal = ModLabSpacing.ExtraSmall),
    )
}

@Composable
fun ModLabTonePill(text: String, tone: ModLabIconTone = ModLabIconTone.SECONDARY, modifier: Modifier = Modifier) {
    val (container, content) = tone.toColors()
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = container,
        contentColor = content,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = ModLabSpacing.Small,
                vertical = 2.dp,
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> ModLabSingleChoiceSegmentedRow(
    items: List<T>,
    selectedItem: T,
    labelProvider: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconProvider: (@Composable (T) -> ImageVector)? = null,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        items.forEachIndexed { index, item ->
            val selected = item == selectedItem
            SegmentedButton(
                selected = selected,
                onClick = { onSelect(item) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index = index, count = items.size),
                icon = {
                    if (iconProvider != null) {
                        SegmentedButtonDefaults.Icon(active = selected) {
                            Icon(
                                imageVector = iconProvider(item),
                                contentDescription = null,
                                modifier = Modifier.size(SegmentedButtonDefaults.IconSize),
                            )
                        }
                    } else {
                        SegmentedButtonDefaults.Icon(active = selected)
                    }
                },
                label = {
                    Text(
                        text = labelProvider(item),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
private fun ModLabIconTone.toColors(): Pair<Color, Color> = when (this) {
    ModLabIconTone.PRIMARY ->
        MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer

    ModLabIconTone.SECONDARY ->
        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer

    ModLabIconTone.TERTIARY ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer

    ModLabIconTone.NEUTRAL ->
        MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant

    ModLabIconTone.ERROR ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
}

private val TONAL_ICON_BADGE_SIZE = 40.dp
private val TONAL_ICON_GLYPH_SIZE = 20.dp
