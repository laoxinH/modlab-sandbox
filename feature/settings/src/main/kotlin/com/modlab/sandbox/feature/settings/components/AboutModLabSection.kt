package com.modlab.sandbox.feature.settings.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ModLabVersion
import com.modlab.sandbox.feature.settings.RuntimeEnvironmentSpec
import com.modlab.sandbox.feature.settings.RuntimeSpecId

/**
 * Brand hero card displaying the ModLab app icon, version, and concise capability pills.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ModLabBrandHeroCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val appIconBitmap = remember(context) {
        runCatching {
            val drawable = context.packageManager.getApplicationIcon(context.packageName)
            drawable.toBitmapSafe(HERO_ICON_PX)
        }.getOrNull()
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
            ) {
                BrandIconBox(bitmap = appIconBitmap)
                Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                    ) {
                        Text(
                            text = ModLabVersion.FRAMEWORK_NAME,
                            style = MaterialTheme.typography.titleLargeEmphasized,
                        )
                        ModLabTonePill(
                            text = "v${ModLabVersion.VERSION_NAME}",
                            tone = ModLabIconTone.PRIMARY,
                        )
                    }
                    Text(
                        text = "无 Root 应用隔离沙盒与 Xposed 模块容器",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                ModLabTonePill(text = "Android 14+", tone = ModLabIconTone.SECONDARY)
                ModLabTonePill(text = "64位", tone = ModLabIconTone.NEUTRAL)
                ModLabTonePill(text = "16KB 页对齐", tone = ModLabIconTone.NEUTRAL)
                ModLabTonePill(
                    text = "API 101–${ModLabVersion.XPOSED_API_VERSION}",
                    tone = ModLabIconTone.TERTIARY,
                )
                ModLabTonePill(
                    text = "旧版 82–93",
                    tone = ModLabIconTone.TERTIARY,
                )
            }
        }
    }
}

@Composable
private fun BrandIconBox(bitmap: Bitmap?) {
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = ModLabVersion.FRAMEWORK_NAME,
            modifier = Modifier
                .size(HERO_ICON_SIZE)
                .clip(RoundedCornerShape(16.dp)),
        )
    } else {
        Box(
            modifier = Modifier
                .size(HERO_ICON_SIZE)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = ModLabIcons.Shield,
                contentDescription = ModLabVersion.FRAMEWORK_NAME,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * BottomSheet displaying static runtime environment details, open-source acknowledgements,
 * and rootless capability boundaries without fake clickable ripples.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RuntimeAndAboutSheet(runtimeSpecs: List<RuntimeEnvironmentSpec>, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ModLabSpacing.Large)
                .padding(bottom = ModLabSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Text(
                text = "运行环境与开源致谢",
                style = MaterialTheme.typography.titleLargeEmphasized,
            )
            SettingsSectionHeader(title = "运行环境规格")
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                runtimeSpecs.forEachIndexed { index, spec ->
                    StaticInfoRow(
                        title = spec.title,
                        detail = spec.detail,
                        badge = spec.value,
                        icon = spec.id.toSpecIcon(),
                        index = index,
                        count = runtimeSpecs.size,
                    )
                }
            }
            SettingsSectionHeader(title = "开源致谢与能力边界")
            val aboutEntries = buildStaticAboutEntries()
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                aboutEntries.forEachIndexed { index, entry ->
                    StaticInfoRow(
                        title = entry.title,
                        detail = entry.detail,
                        badge = entry.badge,
                        icon = entry.icon(),
                        index = index,
                        count = aboutEntries.size,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StaticInfoRow(title: String, detail: String, badge: String?, icon: ImageVector, index: Int, count: Int) {
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    Surface(
        shape = shapes.shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModLabTonalIconBadge(icon = icon, tone = ModLabIconTone.NEUTRAL)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    badge?.let { ModLabTonePill(text = it, tone = ModLabIconTone.SECONDARY) }
                }
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private data class StaticAboutEntry(
    val title: String,
    val detail: String,
    val badge: String?,
    val icon: @Composable () -> ImageVector,
)

private fun buildStaticAboutEntries(): List<StaticAboutEntry> = listOf(
    StaticAboutEntry(
        title = "核心引擎技术栈",
        detail = "LSPLT 静态 PLT/GOT · LSPlant ART Hook · ShadowHook · " +
            "Binder Stub 回环 · libxposed API 101–${ModLabVersion.XPOSED_API_VERSION} / 旧版 API 82–93",
        badge = "Apache-2.0",
        icon = { ModLabIcons.Code },
    ),
    StaticAboutEntry(
        title = "开源依赖致谢",
        detail = "LSPlant (LGPL-3.0 动态链接)、ShadowHook (MIT)、xDL (MIT)、" +
            "AndroidHiddenApiBypass (Apache-2.0)、libxposed API & Service (Apache-2.0)",
        badge = null,
        icon = { ModLabIcons.VerifiedUser },
    ),
    StaticAboutEntry(
        title = "无 Root 能力边界",
        detail = "仅支持 64 位 Android 14+；硬件 Keystore / TEE 设备 attestation 与 " +
            "Play Integrity Strong 属于系统硬件边界，无法在无 Root 容器中绕过。",
        badge = null,
        icon = { ModLabIcons.Shield },
    ),
)

@Composable
private fun RuntimeSpecId.toSpecIcon(): ImageVector = when (this) {
    RuntimeSpecId.ANDROID_BASELINE -> ModLabIcons.Android
    RuntimeSpecId.ABI_PAGE_SIZE -> ModLabIcons.Memory
    RuntimeSpecId.XPOSED_RUNTIME -> ModLabIcons.Code
    RuntimeSpecId.NATIVE_IO_BACKEND -> ModLabIcons.FolderCopy
}

private fun Drawable.toBitmapSafe(sizePx: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    setBounds(0, 0, sizePx, sizePx)
    draw(canvas)
    return bitmap
}

private val HERO_ICON_SIZE = 52.dp
private const val HERO_ICON_PX = 144
