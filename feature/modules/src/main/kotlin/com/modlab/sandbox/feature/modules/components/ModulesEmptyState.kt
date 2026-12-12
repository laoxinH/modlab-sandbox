package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModulesLoadingState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ContainedLoadingIndicator()
        Text(
            text = "正在加载 Xposed 模块...",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModulesEmptyState(
    isFiltered: Boolean,
    isRefreshingHost: Boolean,
    isImporting: Boolean,
    onRefreshHostModules: () -> Unit,
    onImportLocalApk: () -> Unit,
    onResetFilter: () -> Unit,
    modifier: Modifier = Modifier,
    isSearchActive: Boolean = false,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = ModLabSpacing.Large),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Icon(
                    imageVector = ModLabIcons.Extension,
                    contentDescription = null,
                    modifier = Modifier.padding(ModLabSpacing.Medium),
                )
            }
            Text(
                text = when {
                    isSearchActive -> "未找到匹配的模块"
                    isFiltered -> "当前来源筛选下暂无模块"
                    else -> "尚未发现 Xposed 模块"
                },
                style = MaterialTheme.typography.titleLargeEmphasized,
                textAlign = TextAlign.Center,
            )
            Text(
                text = when {
                    isSearchActive -> "请尝试更换关键词，或清除搜索条件查看全部模块。"
                    isFiltered -> "切换到「全部」以查看宿主机已装与本地导入的所有 libxposed API 102 模块。"
                    else -> "支持扫描宿主机已安装的 libxposed API 102 模块，或通过文件选择器直接导入本地模块 APK。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (isFiltered || isSearchActive) {
                TextButton(onClick = onResetFilter) {
                    Text(text = if (isSearchActive) "清除搜索" else "显示全部模块")
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
                    FilledTonalButton(
                        onClick = onRefreshHostModules,
                        enabled = !isRefreshingHost,
                    ) {
                        Icon(
                            imageVector = ModLabIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(text = if (isRefreshingHost) "扫描中..." else "扫描宿主")
                    }
                    Button(
                        onClick = onImportLocalApk,
                        enabled = !isImporting,
                    ) {
                        Icon(
                            imageVector = ModLabIcons.Add,
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(text = if (isImporting) "导入中..." else "导入 APK")
                    }
                }
            }
        }
    }
}
