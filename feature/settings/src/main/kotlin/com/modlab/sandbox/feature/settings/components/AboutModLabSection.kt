package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ModLabVersion

private data class AboutInfoEntry(
    val title: String,
    val detail: String,
    val badge: String?,
    val icon: @Composable () -> ImageVector,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AboutModLabSection(modifier: Modifier = Modifier) {
    val entries = listOf(
        AboutInfoEntry(
            title = ModLabVersion.FRAMEWORK_NAME,
            detail = "无 Root Android 15–17+ 应用虚拟容器与现代 Xposed 引擎",
            badge = "v${ModLabVersion.VERSION_NAME}",
            icon = { ModLabIcons.Info },
        ),
        AboutInfoEntry(
            title = "核心引擎技术栈",
            detail = "LSPLT 静态 PLT/GOT · LSPlant ART Hook · ShadowHook · " +
                "libxposed API ${ModLabVersion.XPOSED_API_VERSION}",
            badge = "Apache-2.0",
            icon = { ModLabIcons.Code },
        ),
        AboutInfoEntry(
            title = "开源依赖致谢",
            detail = "LSPlant (LGPL-3.0 动态链接)、ShadowHook & ByteHook (MIT)、xDL (MIT)、" +
                "AndroidHiddenApiBypass (Apache-2.0)、libxposed API & Service (Apache-2.0)",
            badge = null,
            icon = { ModLabIcons.VerifiedUser },
        ),
        AboutInfoEntry(
            title = "无 Root 能力边界说明",
            detail = "仅支持 64 位 Android 15+；硬件 Keystore / TEE 登录态与 Play Integrity Strong、" +
                "以及强商业加固壳的多维非 syscall 反虚拟化校验属用户态容器客观边界。",
            badge = null,
            icon = { ModLabIcons.Shield },
        ),
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "关于 ModLab Sandbox")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            entries.forEachIndexed { index, entry ->
                AboutEntryRow(entry = entry, index = index, count = entries.size)
            }
        }
    }
}

@Composable
private fun AboutEntryRow(entry: AboutInfoEntry, index: Int, count: Int) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = {},
        leadingContent = {
            Icon(
                imageVector = entry.icon(),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
            )
        },
        supportingContent = {
            Text(
                text = entry.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = entry.badge?.let { badgeText ->
            {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(
                            horizontal = ModLabSpacing.Small,
                            vertical = ModLabSpacing.ExtraSmall,
                        ),
                    )
                }
            }
        },
    ) {
        Text(
            text = entry.title,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}
