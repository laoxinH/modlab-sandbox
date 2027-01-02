package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabSearchBar
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.modules.ScopeEditorState
import com.modlab.sandbox.feature.modules.ScopeTargetKey
import kotlin.math.roundToInt

private val MIN_SHEET_VISIBLE_HEIGHT = 280.dp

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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val density = LocalDensity.current
    val minHeightPx = with(density) { MIN_SHEET_VISIBLE_HEIGHT.roundToPx() }
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0
    LaunchedEffect(isImeVisible) {
        if (isImeVisible && sheetState.currentValue != SheetValue.Expanded) {
            sheetState.expand()
        }
    }
    val sections = remember(editorState, installedApps) {
        buildScopeSections(editorState = editorState, installedApps = installedApps)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .pinnedBottomSheetHeight(sheetState = sheetState, minHeightPx = minHeightPx)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = ModLabSpacing.Medium)
                .padding(bottom = ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            ScopeSheetHeader(
                moduleName = editorState.module.name,
                selectedCount = editorState.selectedTargets.size,
                totalApps = installedApps.size,
                isStaticScope = editorState.module.staticScope,
                onSelectAll = onSelectAll,
                onClearAll = onClearAll,
            )
            ScopeSheetBody(
                editorState = editorState,
                installedApps = installedApps,
                sections = sections,
                iconBadgePolicy = iconBadgePolicy,
                onSearchQueryChange = onSearchQueryChange,
                onToggleTarget = onToggleTarget,
                onApplyRecommended = onApplyRecommended,
                modifier = Modifier.weight(1f),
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

@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.pinnedBottomSheetHeight(sheetState: SheetState, minHeightPx: Int): Modifier =
    layout { measurable, constraints ->
        val fullHeight = constraints.maxHeight
        val sheetOffset = runCatching { sheetState.requireOffset() }.getOrNull()
        val visibleHeight = if (sheetOffset != null && sheetOffset.isFinite()) {
            (fullHeight - sheetOffset.roundToInt()).coerceIn(minHeightPx.coerceAtMost(fullHeight), fullHeight)
        } else {
            fullHeight
        }
        val placeable = measurable.measure(
            constraints.copy(minHeight = visibleHeight, maxHeight = visibleHeight),
        )
        // Always report fullHeight so ModalBottomSheet keeps stable half/full anchors with zero feedback loop.
        layout(placeable.width, fullHeight) {
            placeable.placeRelative(0, 0)
        }
    }

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScopeSheetHeader(
    moduleName: String,
    selectedCount: Int,
    totalApps: Int,
    isStaticScope: Boolean,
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
            if (totalApps > 0 && !isStaticScope) {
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
    sections: ScopeListSections,
    iconBadgePolicy: IconBadgePolicy,
    onSearchQueryChange: (String) -> Unit,
    onToggleTarget: (ScopeTargetKey) -> Unit,
    onApplyRecommended: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (editorState.isLoadingScopes) {
        ScopeSheetLoadingState(modifier = modifier)
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        renderScopeBannersAndSearch(
            editorState = editorState,
            showSearch = installedApps.isNotEmpty() || sections.hasRecommendedGroup,
            onSearchQueryChange = onSearchQueryChange,
        )
        if (editorState.isSearchActive && sections.recommendedItems.isEmpty() && sections.otherApps.isEmpty()) {
            item(key = "scope_empty_search") {
                ScopeEmptySearchCard(onClearSearch = { onSearchQueryChange("") })
            }
            return@LazyColumn
        }
        if (sections.hasRecommendedGroup) {
            renderRecommendedScopeItems(
                editorState = editorState,
                sections = sections,
                iconBadgePolicy = iconBadgePolicy,
                onToggleTarget = onToggleTarget,
                onApplyRecommended = onApplyRecommended,
            )
        }
        renderOtherScopeApps(
            editorState = editorState,
            sections = sections,
            iconBadgePolicy = iconBadgePolicy,
            onToggleTarget = onToggleTarget,
        )
        if (installedApps.isEmpty()) {
            item(key = "scope_empty_sandbox") {
                ScopeEmptySandboxCard()
            }
        }
    }
}

private fun LazyListScope.renderScopeBannersAndSearch(
    editorState: ScopeEditorState,
    showSearch: Boolean,
    onSearchQueryChange: (String) -> Unit,
) {
    when {
        editorState.module.staticScope -> item(key = "scope_static_info_badge") {
            StaticScopeInfoBadge()
        }

        editorState.selectedTargets.isEmpty() && editorState.module.defaultScopes.isNotEmpty() ->
            item(key = "scope_default_fallback_banner") {
                DefaultScopeFallbackBanner()
            }
    }
    if (showSearch) {
        item(key = "scope_search_bar") {
            ModLabSearchBar(
                query = editorState.searchQuery,
                onQueryChange = onSearchQueryChange,
                placeholder = "搜索目标应用、别名或包名",
                modifier = Modifier.padding(vertical = ModLabSpacing.ExtraSmall),
            )
        }
    }
}

private fun LazyListScope.renderOtherScopeApps(
    editorState: ScopeEditorState,
    sections: ScopeListSections,
    iconBadgePolicy: IconBadgePolicy,
    onToggleTarget: (ScopeTargetKey) -> Unit,
) {
    if (sections.otherApps.isEmpty()) return
    if (sections.hasRecommendedGroup) {
        item(key = "scope_other_apps_header") {
            ScopeGroupHeader(
                title = "其他沙盒应用 (${sections.otherApps.size})",
                isPrimary = false,
            )
        }
    }
    itemsIndexed(
        items = sections.otherApps,
        key = { _, app -> app.instanceKey },
    ) { index, app ->
        val targetKey = ScopeTargetKey(app.packageName, app.userId)
        ScopeAppTargetRow(
            app = app,
            badgePolicy = iconBadgePolicy,
            index = index,
            count = sections.otherApps.size,
            selected = targetKey in editorState.selectedTargets,
            onToggle = { onToggleTarget(targetKey) },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScopeSheetLoadingState(modifier: Modifier = Modifier) {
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
}

@Composable
private fun ScopeEmptySearchCard(onClearSearch: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "未找到匹配的目标应用",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onClearSearch) { Text(text = "清除搜索") }
        }
    }
}

@Composable
private fun ScopeEmptySandboxCard() {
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
