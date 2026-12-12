package com.modlab.sandbox.feature.apps.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.components.ModLabSearchBar

@Composable
fun AppsSearchBar(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    ModLabSearchBar(
        query = query,
        onQueryChange = onQueryChange,
        placeholder = "搜索应用名称、别名或包名",
        modifier = modifier,
    )
}
