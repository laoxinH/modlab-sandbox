package com.modlab.sandbox.feature.apps.components

import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ICON_CACHE_MAX_ENTRIES = 64
private const val FALLBACK_ICON_PX = 96

private object HostAppIconCache {
    private val cache = LruCache<String, ImageBitmap>(ICON_CACHE_MAX_ENTRIES)

    fun get(packageName: String): ImageBitmap? = synchronized(cache) { cache.get(packageName) }

    fun put(packageName: String, icon: ImageBitmap) = synchronized(cache) { cache.put(packageName, icon) }
}

/**
 * Lazily resolves and caches host application icons on [Dispatchers.IO] in the UI layer so
 * `core:model` and `UiState` stay completely free of Android [Drawable]/[Bitmap] references.
 */
@Composable
fun HostAppIcon(packageName: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val iconBitmap by produceState<ImageBitmap?>(
        initialValue = HostAppIconCache.get(packageName),
        key1 = packageName,
    ) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                loadAndCacheIcon(context.packageManager, packageName)
            }
        }
    }

    val iconSize = ModLabSpacing.Large + ModLabSpacing.Medium
    val loaded = iconBitmap
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = null,
            modifier = modifier
                .size(iconSize)
                .clip(MaterialTheme.shapes.medium),
        )
    } else {
        Surface(
            modifier = modifier.size(iconSize),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Icon(
                imageVector = Icons.Rounded.Android,
                contentDescription = null,
                modifier = Modifier.padding(ModLabSpacing.Small),
            )
        }
    }
}

private fun loadAndCacheIcon(pm: PackageManager, packageName: String): ImageBitmap? = runCatching {
    val drawable = pm.getApplicationIcon(packageName)
    val bitmap = drawableToBitmap(drawable).asImageBitmap()
    HostAppIconCache.put(packageName, bitmap)
    bitmap
}.getOrNull()

private fun drawableToBitmap(drawable: Drawable): Bitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return drawable.bitmap
    }
    val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: FALLBACK_ICON_PX
    val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: FALLBACK_ICON_PX
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bitmap
}
