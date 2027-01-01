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
import com.modlab.sandbox.feature.modules.ModuleStatusFilter
import com.modlab.sandbox.feature.modules.ModulesEmptyStateModel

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
    model: ModulesEmptyStateModel,
    onRefreshHostModules: () -> Unit,
    onImportLocalApk: () -> Unit,
    onSwitchStatusFilter: (ModuleStatusFilter) -> Unit,
    onResetFilter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isEmptyEnabledWithDisabled =
        !model.isSearchActive &&
            model.statusFilter == ModuleStatusFilter.ENABLED &&
            model.disabledCountInSource > 0
    val isEmptyDisabledWithEnabled =
        !model.isSearchActive &&
            model.statusFilter == ModuleStatusFilter.DISABLED &&
            model.enabledCountInSource > 0
    val (title, body) = resolveEmptyCopy(model, isEmptyEnabledWithDisabled, isEmptyDisabledWithEnabled)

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
            Text(text = title, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            ModulesEmptyActions(
                model = model,
                isEmptyEnabledWithDisabled = isEmptyEnabledWithDisabled,
                isEmptyDisabledWithEnabled = isEmptyDisabledWithEnabled,
                onRefreshHostModules = onRefreshHostModules,
                onImportLocalApk = onImportLocalApk,
                onSwitchStatusFilter = onSwitchStatusFilter,
                onResetFilter = onResetFilter,
            )
        }
    }
}

private fun resolveEmptyCopy(
    model: ModulesEmptyStateModel,
    isEmptyEnabledWithDisabled: Boolean,
    isEmptyDisabledWithEnabled: Boolean,
): Pair<String, String> = when {
    model.isSearchActive -> "未找到匹配的模块" to "请尝试更换关键词，或清除搜索条件查看当前分类模块。"

    isEmptyEnabledWithDisabled ->
        "当前分类下暂无已启用模块" to "当前有 ${model.disabledCountInSource} 个未启用模块，可前往启用并配置作用范围。"

    isEmptyDisabledWithEnabled ->
        "当前分类下暂无未启用模块" to "当前来源下的 ${model.enabledCountInSource} 个模块均已启用。"

    model.hasAnyModules ->
        "当前来源筛选下暂无模块" to "切换到「全部」以查看本机已装与本地导入的所有 Xposed 模块。"

    else ->
        "尚未发现 Xposed 模块" to "支持下拉刷新扫描本机已安装的 Xposed 模块，或点击右下角导入本地模块 APK。"
}

@Suppress("LongParameterList")
@Composable
private fun ModulesEmptyActions(
    model: ModulesEmptyStateModel,
    isEmptyEnabledWithDisabled: Boolean,
    isEmptyDisabledWithEnabled: Boolean,
    onRefreshHostModules: () -> Unit,
    onImportLocalApk: () -> Unit,
    onSwitchStatusFilter: (ModuleStatusFilter) -> Unit,
    onResetFilter: () -> Unit,
) {
    when {
        isEmptyEnabledWithDisabled -> FilledTonalButton(
            onClick = { onSwitchStatusFilter(ModuleStatusFilter.DISABLED) },
        ) {
            Text(text = "查看未启用模块 (${model.disabledCountInSource})")
        }

        isEmptyDisabledWithEnabled -> FilledTonalButton(
            onClick = { onSwitchStatusFilter(ModuleStatusFilter.ENABLED) },
        ) {
            Text(text = "查看已启用模块 (${model.enabledCountInSource})")
        }

        model.hasAnyModules || model.isSearchActive -> TextButton(onClick = onResetFilter) {
            Text(text = if (model.isSearchActive) "清除搜索" else "显示全部模块")
        }

        else -> Row(horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
            FilledTonalButton(onClick = onRefreshHostModules, enabled = !model.isRefreshingHost) {
                Icon(
                    imageVector = ModLabIcons.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(text = if (model.isRefreshingHost) "扫描中..." else "扫描本机")
            }
            Button(onClick = onImportLocalApk, enabled = !model.isImporting) {
                Icon(
                    imageVector = ModLabIcons.Add,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(text = if (model.isImporting) "导入中..." else "导入 APK")
            }
        }
    }
}
