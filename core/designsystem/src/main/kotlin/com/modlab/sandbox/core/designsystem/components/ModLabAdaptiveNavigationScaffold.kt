package com.modlab.sandbox.core.designsystem.components

import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun ModLabAdaptiveNavigationScaffold(
    destinations: List<ModLabNavDestination>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    NavigationSuiteScaffold(
        modifier = modifier,
        navigationSuiteItems = {
            destinations.forEach { destination ->
                val isSelected = destination.id == selectedId
                item(
                    selected = isSelected,
                    onClick = { onSelect(destination.id) },
                    icon = {
                        Icon(
                            imageVector = if (isSelected) {
                                destination.selectedIcon
                            } else {
                                destination.unselectedIcon
                            },
                            contentDescription = destination.label,
                        )
                    },
                    label = { Text(text = destination.label) },
                )
            }
        },
        content = content,
    )
}
