package com.modlab.sandbox.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabSearchBar
import com.modlab.sandbox.core.designsystem.components.ModLabTopAppBar
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CrashLogViewerScreen(
    title: String,
    subtitle: String,
    uiState: CrashLogViewerUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onExport: (String) -> Unit,
    onShare: (String) -> Unit,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var selectedTab by remember { mutableStateOf(CrashLogViewerTab.SUMMARY) }
    var searchQuery by remember { mutableStateOf("") }

    Scaffold(
        modifier = modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ModLabTopAppBar(
                title = title,
                subtitle = subtitle,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = ModLabIcons.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(imageVector = ModLabIcons.Refresh, contentDescription = "刷新日志")
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (uiState) {
                CrashLogViewerUiState.Loading -> CrashLogLoadingBody()

                is CrashLogViewerUiState.Error -> CrashLogErrorBody(
                    message = uiState.message,
                    onRetry = onRefresh,
                )

                is CrashLogViewerUiState.Ready -> CrashLogReadyBody(
                    state = uiState,
                    selectedTab = selectedTab,
                    searchQuery = searchQuery,
                    onSelectTab = { selectedTab = it },
                    onSearchChange = { searchQuery = it },
                    onExport = { onExport(uiState.rawReport) },
                    onShare = { onShare(uiState.rawReport) },
                    onCopy = { onCopy(uiState.rawReport) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CrashLogLoadingBody() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            ContainedLoadingIndicator()
            Text(
                text = "正在收集启动与闪退日志…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CrashLogErrorBody(message: String, onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().padding(ModLabSpacing.Large),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Icon(
                imageVector = ModLabIcons.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(ModLabSpacing.Large * ERROR_ICON_MULTIPLIER),
            )
            Text(text = message, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onRetry) { Text(text = "重新加载") }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CrashLogReadyBody(
    state: CrashLogViewerUiState.Ready,
    selectedTab: CrashLogViewerTab,
    searchQuery: String,
    onSelectTab: (CrashLogViewerTab) -> Unit,
    onSearchChange: (String) -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            CrashLogTabBar(
                selectedTab = selectedTab,
                sectionCount = state.sections.size,
                lineCount = state.lines.size,
                onSelectTab = onSelectTab,
            )
            when (selectedTab) {
                CrashLogViewerTab.SUMMARY -> CrashLogSummaryList(
                    sections = state.sections,
                    modifier = Modifier.weight(1f),
                )

                CrashLogViewerTab.FULL_LOG -> CrashLogFullTextList(
                    lines = state.lines,
                    searchQuery = searchQuery,
                    onSearchChange = onSearchChange,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        CrashLogFloatingActions(
            onExport = onExport,
            onShare = onShare,
            onCopy = onCopy,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CrashLogTabBar(
    selectedTab: CrashLogViewerTab,
    sectionCount: Int,
    lineCount: Int,
    onSelectTab: (CrashLogViewerTab) -> Unit,
) {
    val tabs = CrashLogViewerTab.entries
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ModLabSpacing.Medium, vertical = ModLabSpacing.Small),
    ) {
        tabs.forEachIndexed { index, tab ->
            val selected = tab == selectedTab
            val label = when (tab) {
                CrashLogViewerTab.SUMMARY -> "崩溃摘要 ($sectionCount)"
                CrashLogViewerTab.FULL_LOG -> "完整日志 ($lineCount 行)"
            }
            val icon = when (tab) {
                CrashLogViewerTab.SUMMARY -> ModLabIcons.BugReport
                CrashLogViewerTab.FULL_LOG -> ModLabIcons.Terminal
            }
            SegmentedButton(
                selected = selected,
                onClick = { onSelectTab(tab) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                icon = {
                    SegmentedButtonDefaults.Icon(active = selected) {
                        Icon(imageVector = icon, contentDescription = null)
                    }
                },
            ) {
                Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CrashLogSummaryList(sections: List<CrashLogSection>, modifier: Modifier = Modifier) {
    val bottomPadding = FloatingToolbarDefaults.ContainerSize +
        FloatingToolbarDefaults.ScreenOffset +
        ModLabSpacing.Large
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = ModLabSpacing.Medium,
            top = ModLabSpacing.Small,
            end = ModLabSpacing.Medium,
            bottom = bottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        items(items = sections, key = { it.id }) { section ->
            CrashLogSectionCard(section = section)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CrashLogSectionCard(section: CrashLogSection) {
    val containerColor = if (section.isCritical) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val titleColor = if (section.isCritical) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(containerColor = containerColor),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = titleColor,
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(
                        text = section.body,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(ModLabSpacing.Small),
                    )
                }
            }
        }
    }
}

private data class IndexedLogLine(val lineNumber: Int, val text: String)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CrashLogFullTextList(
    lines: List<String>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trimmedQuery = searchQuery.trim()
    val filteredLines = remember(lines, trimmedQuery) {
        lines.mapIndexedNotNull { idx, text ->
            if (trimmedQuery.isEmpty() || text.contains(trimmedQuery, ignoreCase = true)) {
                IndexedLogLine(lineNumber = idx + 1, text = text)
            } else {
                null
            }
        }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(trimmedQuery) {
        if (filteredLines.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }
    val bottomPadding = FloatingToolbarDefaults.ContainerSize +
        FloatingToolbarDefaults.ScreenOffset +
        ModLabSpacing.Large

    Column(modifier = modifier.fillMaxSize()) {
        ModLabSearchBar(
            query = searchQuery,
            onQueryChange = onSearchChange,
            placeholder = "搜索日志关键词",
            modifier = Modifier.padding(horizontal = ModLabSpacing.Medium, vertical = ModLabSpacing.ExtraSmall),
        )
        if (trimmedQuery.isNotEmpty()) {
            Text(
                text = "匹配 ${filteredLines.size} / ${lines.size} 行",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = ModLabSpacing.Medium, vertical = ModLabSpacing.ExtraSmall),
            )
        }
        if (filteredLines.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(ModLabSpacing.Large),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (trimmedQuery.isNotEmpty()) "未找到包含「$trimmedQuery」的日志行" else "暂无日志内容",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = ModLabSpacing.Medium,
                    top = ModLabSpacing.Small,
                    end = ModLabSpacing.Medium,
                    bottom = bottomPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall / 2),
            ) {
                items(items = filteredLines, key = { it.lineNumber }) { entry ->
                    CrashLogLineItem(entry = entry, showLineNumber = trimmedQuery.isNotEmpty())
                }
            }
        }
    }
}

@Composable
private fun CrashLogLineItem(entry: IndexedLogLine, showLineNumber: Boolean) {
    val line = entry.text
    val isErrorLine = line.contains("FATAL") ||
        line.contains("Exception") ||
        line.contains("Error") ||
        line.contains("GUEST_ABNORMAL_EXIT") ||
        line.contains("SIGSEGV") ||
        line.contains("SIGBUS") ||
        line.contains("SIGKILL") ||
        line.contains("SIGILL") ||
        line.contains("SIGSYS")
    val displayText = if (showLineNumber) "L${entry.lineNumber}: $line" else line
    SelectionContainer {
        Text(
            text = displayText,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = if (isErrorLine) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CrashLogFloatingActions(
    onExport: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
        modifier = modifier.padding(bottom = FloatingToolbarDefaults.ScreenOffset),
    ) {
        Button(onClick = onExport) {
            Icon(
                imageVector = ModLabIcons.Download,
                contentDescription = null,
                modifier = Modifier.size(ModLabSpacing.Medium),
            )
            Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
            Text(text = "导出日志")
        }
        Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
        IconButton(onClick = onShare) {
            Icon(imageVector = ModLabIcons.Share, contentDescription = "分享日志")
        }
        IconButton(onClick = onCopy) {
            Icon(imageVector = ModLabIcons.ContentCopy, contentDescription = "复制日志")
        }
    }
}

private const val ERROR_ICON_MULTIPLIER = 2
