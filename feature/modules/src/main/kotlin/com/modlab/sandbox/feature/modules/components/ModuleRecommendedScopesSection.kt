package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.modules.ScopeEditorState
import com.modlab.sandbox.feature.modules.ScopeTargetKey

internal fun buildScopeSections(editorState: ScopeEditorState, installedApps: List<VirtualApp>): ScopeListSections {
    val recommendedPackages = editorState.module.defaultScopes.distinct()
    val hasRecommendedGroup = recommendedPackages.isNotEmpty()
    val recommendedPkgSet = recommendedPackages.toSet()
    val needle = editorState.searchQuery.trim()
    val appsByPkg = installedApps.groupBy { it.packageName }

    val recommendedItems = buildList {
        for (pkg in recommendedPackages) {
            val matchedApps = appsByPkg[pkg].orEmpty()
            if (matchedApps.isEmpty()) {
                if (needle.isEmpty() || pkg.contains(needle, ignoreCase = true)) {
                    add(RecommendedScopeItem.Unimported(pkg))
                }
            } else {
                matchedApps
                    .filter { app -> app.matchesQuery(needle) }
                    .forEach { app -> add(RecommendedScopeItem.Imported(app)) }
            }
        }
    }

    val filteredApps = editorState.filterApps(installedApps)
    val otherApps = if (hasRecommendedGroup) {
        filteredApps.filterNot { it.packageName in recommendedPkgSet }
    } else {
        filteredApps
    }

    val importedRecommendedKeys = installedApps
        .filter { it.packageName in recommendedPkgSet }
        .mapTo(linkedSetOf()) { ScopeTargetKey(it.packageName, it.userId) }

    val allSelected = importedRecommendedKeys.isNotEmpty() &&
        importedRecommendedKeys.all { it in editorState.selectedTargets }

    return ScopeListSections(
        hasRecommendedGroup = hasRecommendedGroup,
        recommendedItems = recommendedItems,
        otherApps = otherApps,
        importedRecommendedKeys = importedRecommendedKeys,
        allRecommendedImportedSelected = allSelected,
    )
}

private fun VirtualApp.matchesQuery(needle: String): Boolean {
    if (needle.isEmpty()) return true
    return label.contains(needle, ignoreCase = true) ||
        packageName.contains(needle, ignoreCase = true) ||
        displayAlias.orEmpty().contains(needle, ignoreCase = true)
}

@Composable
internal fun StaticScopeInfoBadge() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = ModLabSpacing.ExtraSmall),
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
                text = "该模块已固定生效范围，仅对下方推荐应用自动生效，无需额外勾选其他应用",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
internal fun DefaultScopeFallbackBanner() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = ModLabSpacing.ExtraSmall),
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

internal fun LazyListScope.renderRecommendedScopeItems(
    editorState: ScopeEditorState,
    sections: ScopeListSections,
    iconBadgePolicy: IconBadgePolicy,
    onToggleTarget: (ScopeTargetKey) -> Unit,
    onApplyRecommended: () -> Unit,
) {
    if (sections.recommendedItems.isEmpty()) return
    val showQuickApply = !editorState.module.staticScope && sections.importedRecommendedKeys.isNotEmpty()
    item(key = "scope_recommended_header") {
        ScopeGroupHeader(
            title = "推荐应用 (${sections.recommendedItems.size})",
            isPrimary = true,
            trailingAction = if (showQuickApply) {
                {
                    TextButton(
                        onClick = onApplyRecommended,
                        enabled = !sections.allRecommendedImportedSelected,
                    ) {
                        Text(text = "应用推荐")
                    }
                }
            } else {
                null
            },
        )
    }
    itemsIndexed(
        items = sections.recommendedItems,
        key = { _, item -> item.key },
    ) { index, item ->
        when (item) {
            is RecommendedScopeItem.Imported -> {
                val targetKey = ScopeTargetKey(item.app.packageName, item.app.userId)
                ScopeAppTargetRow(
                    app = item.app,
                    badgePolicy = iconBadgePolicy,
                    index = index,
                    count = sections.recommendedItems.size,
                    selected = targetKey in editorState.selectedTargets,
                    onToggle = { onToggleTarget(targetKey) },
                )
            }

            is RecommendedScopeItem.Unimported -> {
                UnimportedRecommendedScopeRow(
                    packageName = item.packageName,
                    index = index,
                    count = sections.recommendedItems.size,
                )
            }
        }
    }
}
