package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.feature.modules.ScopeTargetKey

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ModuleRecommendedScopesSection(
    module: XposedModule,
    installedApps: List<VirtualApp>,
    selectedTargets: Set<ScopeTargetKey>,
    onToggleTarget: (ScopeTargetKey) -> Unit,
    onApplyRecommended: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!module.staticScope && module.defaultScopes.isEmpty()) return
    val appsByPkg = installedApps.groupBy { it.packageName }
    val importedMatchCount = module.defaultScopes.sumOf { pkg -> appsByPkg[pkg].orEmpty().size }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        if (module.staticScope) {
            StaticScopeInfoBadge()
        }
        if (module.defaultScopes.isNotEmpty()) {
            RecommendedScopeCard(
                recommendedPackages = module.defaultScopes,
                appsByPkg = appsByPkg,
                selectedTargets = selectedTargets,
                importedMatchCount = importedMatchCount,
                onToggleTarget = onToggleTarget,
                onApplyRecommended = onApplyRecommended,
            )
        }
    }
}

@Composable
private fun StaticScopeInfoBadge() {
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
                text = "静态作用域模块 · 运行时默认按内置 scope.list 生效",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RecommendedScopeCard(
    recommendedPackages: List<String>,
    appsByPkg: Map<String, List<VirtualApp>>,
    selectedTargets: Set<ScopeTargetKey>,
    importedMatchCount: Int,
    onToggleTarget: (ScopeTargetKey) -> Unit,
    onApplyRecommended: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Small),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "推荐作用域 (${recommendedPackages.size})",
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                )
                FilledTonalButton(
                    onClick = onApplyRecommended,
                    enabled = importedMatchCount > 0,
                ) {
                    Icon(
                        imageVector = ModLabIcons.Bolt,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                    Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                    Text(text = "一键应用推荐作用域", style = MaterialTheme.typography.labelMedium)
                }
            }
            for (pkg in recommendedPackages) {
                val matchedApps = appsByPkg[pkg].orEmpty()
                if (matchedApps.isEmpty()) {
                    UnimportedRecommendedRow(packageName = pkg)
                } else {
                    for (app in matchedApps) {
                        val key = ScopeTargetKey(app.packageName, app.userId)
                        ImportedRecommendedRow(
                            app = app,
                            selected = key in selectedTargets,
                            onToggle = { onToggleTarget(key) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportedRecommendedRow(app: VirtualApp, selected: Boolean, onToggle: () -> Unit) {
    Surface(
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = ModLabSpacing.Small, vertical = ModLabSpacing.ExtraSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.displayTitle,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = if (selected) ModLabIcons.Check else ModLabIcons.Add,
                contentDescription = if (selected) "已选中推荐目标" else "勾选推荐目标",
                modifier = Modifier.size(ModLabSpacing.Medium),
            )
        }
    }
}

@Composable
private fun UnimportedRecommendedRow(packageName: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = ModLabSpacing.Small, vertical = ModLabSpacing.ExtraSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = packageName,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "未导入沙盒",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}
