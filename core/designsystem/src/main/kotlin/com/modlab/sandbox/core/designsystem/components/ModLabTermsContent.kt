package com.modlab.sandbox.core.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

data class ModLabTermsSection(val title: String, val body: String, val icon: ImageVector, val tone: ModLabIconTone)

/**
 * Single source of truth for ModLab Sandbox Terms of Use & Privacy Disclaimer,
 * shared between First-Run Onboarding (Step 1) and Settings -> About -> Terms sheet.
 */
object ModLabTermsContent {
    const val HEADER_TITLE = "用户条款与隐私免责声明"
    const val HEADER_SUBTITLE = "请在使用 ModLab Sandbox 前仔细阅读以下说明"

    @Composable
    fun sections(): List<ModLabTermsSection> = listOf(
        ModLabTermsSection(
            title = "工具定位与合规使用",
            body = "ModLab Sandbox 是一款开源的 Android 14+（64 位）无 Root 应用隔离沙盒与" +
                "Xposed 模块容器（支持现代 libxposed API 101–102 及旧版 API 82–93 兼容），" +
                "仅面向个人学习、应用多开体验、隐私隔离与插件开发调试。请勿将其用于绕过金融风控、侵害他人合法权益或违反当地法律法规的用途。",
            icon = ModLabIcons.Shield,
            tone = ModLabIconTone.PRIMARY,
        ),
        ModLabTermsSection(
            title = "100% 本地运行与隐私承诺",
            body = "沙盒应用的数据隔离、模块加载与崩溃诊断均在你的设备本地完成，ModLab 不收集、不上传任何个人身份信息、" +
                "应用数据或使用统计。仅当你主动点击「检查更新」时，才会向 GitHub Releases 公开接口查询最新版本信息。",
            icon = ModLabIcons.PrivacyTip,
            tone = ModLabIconTone.SECONDARY,
        ),
        ModLabTermsSection(
            title = "无 Root 能力边界与风险提示",
            body = "受 Android 安全模型限制，硬件 Keystore / TEE 证明、Play Integrity Strong 等系统硬件校验无法在无 Root 容器中绕过；" +
                "第三方 Xposed 模块的行为与稳定性由各模块作者负责。卸载 ModLab 或清除数据将删除沙盒内应用私有数据，请妥善做好备份。",
            icon = ModLabIcons.Info,
            tone = ModLabIconTone.TERTIARY,
        ),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModLabTermsSectionList(modifier: Modifier = Modifier) {
    val sections = ModLabTermsContent.sections()
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        sections.forEachIndexed { index, section ->
            val shape = ListItemDefaults.segmentedShapes(index = index, count = sections.size).shape
            Surface(
                shape = shape,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(ModLabSpacing.Medium),
                    horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
                    verticalAlignment = Alignment.Top,
                ) {
                    ModLabTonalIconBadge(icon = section.icon, tone = section.tone)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                    ) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = section.body,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModLabTermsModalSheet(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ModLabSpacing.Medium)
                .padding(bottom = ModLabSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                Text(
                    text = ModLabTermsContent.HEADER_TITLE,
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                Text(
                    text = "开源协议：Apache-2.0 · 所有条款均在本地生效",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ModLabTermsSectionList()
        }
    }
}
