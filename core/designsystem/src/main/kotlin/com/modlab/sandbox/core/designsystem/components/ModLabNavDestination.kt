package com.modlab.sandbox.core.designsystem.components

import androidx.compose.ui.graphics.vector.ImageVector

data class ModLabNavDestination(
    val id: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)
