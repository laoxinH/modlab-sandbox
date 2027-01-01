package com.modlab.sandbox.feature.modules.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabSearchBar
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.modules.ScopeEditorState
import com.modlab.sandbox.feature.modules.ScopeTargetKey

private const val SELECTED_INDICATOR_CORNER_PERCENT = 50
private const val UNSELECTED_INDICATOR_CORNER_PERCENT = 24

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModuleScopeBottomSheet(
    editorState: ScopeEditorState,
    installedApps: List<VirtualApp>,
    iconBadgePolicy: IconBadgePolicy,
    onSearchQueryChange: (String) -> Unit,
    onToggleTarget: (ScopeTargetKey) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onApplyRecommended: () -> Unit = {},
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val visibleApps = editorState.filterApps(installedApps)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = ModLabSpacing.Medium)
                .padding(bottom = ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            ScopeSheetHeader(
                moduleName = editorState.module.name,
                selectedCount = editorState.selectedTargets.size,
                totalApps = installedApps.size,
                onSelectAll = onSelectAll,
                onClearAll = onClearAll,
            )
            ScopeSheetBody(
                editorState = editorState,
                installedApps = installedApps,
                visibleApps = visibleApps,
                iconBadgePolicy = iconBadgePolicy,
                onSearchQueryChange = onSearchQueryChange,
                onToggleTarget = onToggleTarget,
                onApplyRecommended = onApplyRecommended,
                modifier = Modifier.weight(1f, fill = false),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ScopeSheetFooter(
                isSaving = editorState.isSaving,
                isLoadingScopes = editorState.isLoadingScopes,
                onDismiss = onDismiss,
                onSave = onSave,
            )
        }
    }
}

@Composable
private fun DefaultScopeFallbackBanner() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Icon(
                imageVector = ModLabIcons.Info,
                contentDescription = null,
                modifier = Modifier.size(ModLabSpacing.Medium),
            )
            Text(
                text = "未手动勾选时将自动对下方推荐应用生效，手动勾选后按你的选择为准",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScopeSheetHeader(
    moduleName: String,
    selectedCount: Int,
    totalApps: Int,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
        Text(
            text = "配置作用范围 · $moduleName",
            style = MaterialTheme.typography.titleLargeEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "已勾选 $selectedCount / $totalApps 个沙盒应用",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (totalApps > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                    TextButton(onClick = onSelectAll) { Text(text = "全选") }
                    TextButton(onClick = onClearAll) { Text(text = "清空") }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScopeSheetBody(
    editorState: ScopeEditorState,
    installedApps: List<VirtualApp>,
    visibleApps: List<VirtualApp>,
    iconBadgePolicy: IconBadgePolicy,
    onSearchQueryChange: (String) -> Unit,
    onToggleTarget: (ScopeTargetKey) -> Unit,
    onApplyRecommended: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (editorState.isLoadingScopes) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = ModLabSpacing.Large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            ContainedLoadingIndicator()
            Text(
                text = "正在读取当前模块作用域...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        if (editorState.selectedTargets.isEmpty() &&
            editorState.module.defaultScopes.isNotEmpty() &&
            !editorState.module.staticScope
        ) {
            item(key = "scope_default_fallback_banner") {
                DefaultScopeFallbackBanner()
                Spacer(modifier = Modifier.size(ModLabSpacing.Small))
            }
        }
        if (editorState.module.staticScope || editorState.module.defaultScopes.isNotEmpty()) {
            item(key = "scope_recommended_section") {
                ModuleRecommendedScopesSection(
                    module = editorState.module,
                    installedApps = installedApps,
                    iconBadgePolicy = iconBadgePolicy,
                    selectedTargets = editorState.selectedTargets,
                    onToggleTarget = onToggleTarget,
                    onApplyRecommended = onApplyRecommended,
                    modifier = Modifier.padding(bottom = ModLabSpacing.Small),
                )
            }
        }
        if (installedApps.isNotEmpty()) {
            item(key = "scope_search_bar") {
                ModLabSearchBar(
                    query = editorState.searchQuery,
                    onQueryChange = onSearchQueryChange,
                    placeholder = "搜索目标应用、别名或包名",
                    modifier = Modifier.padding(bottom = ModLabSpacing.Small),
                )
            }
        }
        when {
            installedApps.isEmpty() -> item(key = "scope_empty_sandbox") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Text(
                        text = "当前沙盒内暂无已安装应用，请先在「应用」页面导入 APK 后再配置作用域。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(ModLabSpacing.Medium),
                    )
                }
            }

            visibleApps.isEmpty() -> item(key = "scope_empty_search") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(ModLabSpacing.Medium),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "未找到匹配的目标应用",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { onSearchQueryChange("") }) { Text(text = "清除搜索") }
                    }
                }
            }

            else -> itemsIndexed(
                items = visibleApps,
                key = { _, app -> app.instanceKey },
            ) { index, app ->
                val targetKey = ScopeTargetKey(app.packageName, app.userId)
                ScopeAppTargetRow(
                    app = app,
                    badgePolicy = iconBadgePolicy,
                    index = index,
                    count = visibleApps.size,
                    selected = targetKey in editorState.selectedTargets,
                    onToggle = { onToggleTarget(targetKey) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScopeAppTargetRow(
    app: VirtualApp,
    badgePolicy: IconBadgePolicy,
    index: Int,
    count: Int,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val indicatorCorner by animateIntAsState(
        targetValue = if (selected) SELECTED_INDICATOR_CORNER_PERCENT else UNSELECTED_INDICATOR_CORNER_PERCENT,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "scope_indicator_shape",
    )
    val indicatorBg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "scope_indicator_bg",
    )
    val indicatorFg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "scope_indicator_fg",
    )

    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onToggle,
        leadingContent = {
            ScopeTargetAppIcon(app = app, badgePolicy = badgePolicy)
        },
        supportingContent = {
            val instanceTag = if (app.isClone) {
                app.displayAlias ?: "分身 ${app.userId}"
            } else {
                "主应用"
            }
            Text(
                text = "$instanceTag · ${app.packageName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Surface(
                shape = RoundedCornerShape(percent = indicatorCorner),
                color = indicatorBg,
                contentColor = indicatorFg,
            ) {
                Icon(
                    imageVector = ModLabIcons.Check,
                    contentDescription = if (selected) "已选中" else "未选中",
                    modifier = Modifier.padding(ModLabSpacing.ExtraSmall),
                )
            }
        },
    ) {
        Text(
            text = app.displayTitle,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ScopeSheetFooter(isSaving: Boolean, isLoadingScopes: Boolean, onDismiss: () -> Unit, onSave: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onDismiss, enabled = !isSaving) {
            Text(text = "取消")
        }
        Button(
            onClick = onSave,
            enabled = !isSaving && !isLoadingScopes,
        ) {
            if (isSaving) {
                CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            }
            Text(text = if (isSaving) "保存中..." else "保存作用域")
        }
    }
}
