package com.modlab.sandbox.feature.apps.components

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import com.modlab.sandbox.core.common.icon.SandboxIconBadgeRenderer
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun VirtualAppIcon(app: VirtualApp, iconBadgePolicy: IconBadgePolicy, modifier: Modifier = Modifier) {
    val iconSize = ModLabSpacing.Large + ModLabSpacing.Large
    val sizePx = with(LocalDensity.current) { iconSize.roundToPx() }
        .coerceAtLeast(SandboxIconBadgeRenderer.DEFAULT_OUTPUT_SIZE_PX)
    val cachedBitmap = remember(app.iconPath, iconBadgePolicy, sizePx) {
        app.iconPath?.takeIf(String::isNotBlank)
            ?.let { SandboxIconMemoryCache.shared.get(it, iconBadgePolicy, sizePx) }
    }
    val loadedBitmap by produceState<Bitmap?>(cachedBitmap, app.iconPath, iconBadgePolicy, sizePx) {
        val path = app.iconPath
        value = if (path.isNullOrBlank()) {
            null
        } else {
            SandboxIconMemoryCache.shared.get(path, iconBadgePolicy, sizePx)
                ?: withContext(Dispatchers.IO) {
                    SandboxIconMemoryCache.shared.getOrLoad(path, iconBadgePolicy, sizePx)
                }
        }
    }

    val bitmap = loadedBitmap
    if (bitmap != null) {
        Image(
            bitmap = remember(bitmap) { bitmap.asImageBitmap() },
            contentDescription = app.label,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(iconSize)
                .clip(MaterialTheme.shapes.medium),
        )
    } else {
        VirtualAppMonogramFallback(app, iconBadgePolicy, modifier.size(iconSize))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VirtualAppMonogramFallback(app: VirtualApp, iconBadgePolicy: IconBadgePolicy, modifier: Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor by animateColorAsState(
        targetValue = if (app.isRunning) colorScheme.primaryContainer else colorScheme.surfaceContainerHighest,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "virtual_app_monogram_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (app.isRunning) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "virtual_app_monogram_fg",
    )
    val monogram = remember(app.label) { app.label.trim().firstOrNull()?.uppercaseChar()?.toString() }

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = MaterialTheme.shapes.medium,
            color = containerColor,
            contentColor = contentColor,
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (monogram != null) {
                    Text(text = monogram, style = MaterialTheme.typography.titleMediumEmphasized)
                } else {
                    Icon(
                        imageVector = ModLabIcons.Android,
                        contentDescription = null,
                        modifier = Modifier.padding(ModLabSpacing.Small),
                    )
                }
            }
        }
        if (iconBadgePolicy.enabled) {
            val badgeAlignment = when (iconBadgePolicy.position) {
                IconBadgePosition.BOTTOM_END -> Alignment.BottomEnd
                IconBadgePosition.BOTTOM_START -> Alignment.BottomStart
            }
            Surface(
                modifier = Modifier
                    .align(badgeAlignment)
                    .size(ModLabSpacing.Medium),
                shape = MaterialTheme.shapes.extraSmall,
                color = colorScheme.primary,
                contentColor = colorScheme.onPrimary,
                border = BorderStroke(ModLabSpacing.ExtraSmall / 2, colorScheme.surface),
            ) {
                Icon(
                    imageVector = ModLabIcons.Shield,
                    contentDescription = null,
                    modifier = Modifier.padding(ModLabSpacing.ExtraSmall / 2),
                )
            }
        }
    }
}
