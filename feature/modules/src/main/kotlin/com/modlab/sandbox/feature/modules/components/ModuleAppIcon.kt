package com.modlab.sandbox.feature.modules.components

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val ENABLED_ICON_CORNER_PERCENT = 50
private const val DISABLED_ICON_CORNER_PERCENT = 26
private const val ICON_BITMAP_SIZE_PX = 128
private const val MODULE_ICON_SIZE_MULTIPLIER = 2
private const val TARGET_ICON_SIZE_MULTIPLIER = 5

/**
 * Renders the real application icon for an [XposedModule] (host-installed or local APK)
 * inside an M3 Expressive shape-morphing container reflecting enabled/disabled state.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModuleAppIcon(module: XposedModule, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val cacheKey = remember(module.packageName, module.apkPath, module.source) {
        "module_icon|${module.source.name}|${module.packageName}|${module.apkPath}|$ICON_BITMAP_SIZE_PX"
    }
    val initialBitmap = remember(cacheKey) { SandboxIconMemoryCache.shared.getByKey(cacheKey) }
    val loadedBitmap by produceState<Bitmap?>(initialValue = initialBitmap, key1 = cacheKey) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                SandboxIconMemoryCache.shared.getOrCompute(cacheKey) {
                    loadModuleIconBitmap(context, module)
                }
            }
        }
    }

    val cornerPercent by animateIntAsState(
        targetValue = if (module.isEnabled) ENABLED_ICON_CORNER_PERCENT else DISABLED_ICON_CORNER_PERCENT,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "module_icon_shape",
    )
    val containerColor by animateColorAsState(
        targetValue = if (module.isEnabled) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "module_icon_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (module.isEnabled) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "module_icon_fg",
    )

    Surface(
        modifier = modifier.size(ModLabSpacing.Large * MODULE_ICON_SIZE_MULTIPLIER),
        shape = RoundedCornerShape(percent = cornerPercent),
        color = containerColor,
        contentColor = contentColor,
    ) {
        val bitmap = loadedBitmap
        if (bitmap != null && !bitmap.isRecycled) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = module.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = when (module.source) {
                        ModuleSource.HOST_INSTALLED -> ModLabIcons.PhoneAndroid
                        ModuleSource.LOCAL_IMPORTED -> ModLabIcons.FolderZip
                    },
                    contentDescription = null,
                    modifier = Modifier.padding(ModLabSpacing.Small),
                )
            }
        }
    }
}

/**
 * Renders the cached real icon (with user's [IconBadgePolicy]) for a target [VirtualApp] inside the scope picker.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ScopeTargetAppIcon(app: VirtualApp, badgePolicy: IconBadgePolicy, modifier: Modifier = Modifier) {
    val cached = remember(app.iconPath, badgePolicy) {
        app.iconPath?.let { SandboxIconMemoryCache.shared.get(it, badgePolicy, ICON_BITMAP_SIZE_PX) }
    }
    val bitmap by produceState<Bitmap?>(initialValue = cached, key1 = app.iconPath, key2 = badgePolicy) {
        if (value == null && !app.iconPath.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) {
                SandboxIconMemoryCache.shared.getOrLoad(app.iconPath, badgePolicy, ICON_BITMAP_SIZE_PX)
            }
        }
    }
    Surface(
        modifier = modifier.size(ModLabSpacing.Small * TARGET_ICON_SIZE_MULTIPLIER),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        val loaded = bitmap
        if (loaded != null && !loaded.isRecycled) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = app.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val initial = app.label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = initial, style = MaterialTheme.typography.titleMediumEmphasized)
            }
        }
    }
}

private fun loadModuleIconBitmap(context: Context, module: XposedModule): Bitmap? {
    val pm = context.packageManager
    val drawable = when (module.source) {
        ModuleSource.HOST_INSTALLED -> runCatching { pm.getApplicationIcon(module.packageName) }.getOrNull()
            ?: loadArchiveDrawable(pm, module.apkPath)

        ModuleSource.LOCAL_IMPORTED -> loadArchiveDrawable(pm, module.apkPath)
            ?: runCatching { pm.getApplicationIcon(module.packageName) }.getOrNull()
    } ?: return null
    return renderDrawableToBitmap(drawable, ICON_BITMAP_SIZE_PX)
}

private fun loadArchiveDrawable(pm: PackageManager, apkPath: String): Drawable? =
    apkPath.takeIf { it.isNotBlank() && File(it).isFile }
        ?.let { path ->
            runCatching { pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0L)) }.getOrNull()
        }
        ?.applicationInfo
        ?.let { appInfo ->
            appInfo.sourceDir = apkPath
            appInfo.publicSourceDir = apkPath
            runCatching { appInfo.loadIcon(pm) }.getOrNull()
        }

private fun renderDrawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap =
    Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
    }
