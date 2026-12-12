package com.modlab.sandbox.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import com.modlab.sandbox.R
import com.modlab.sandbox.core.designsystem.components.ModLabNavDestination
import kotlinx.serialization.Serializable
import kotlin.reflect.KClass

@Serializable
data object AppsDestination

@Serializable
data object ModulesDestination

@Serializable
data object DiagnosticsDestination

@Serializable
data object SettingsDestination

enum class TopLevelDestination(
    val id: String,
    val route: Any,
    val routeClass: KClass<*>,
    @StringRes val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    APPS(
        id = "apps",
        route = AppsDestination,
        routeClass = AppsDestination::class,
        labelRes = R.string.nav_apps,
        selectedIcon = Icons.Filled.Apps,
        unselectedIcon = Icons.Outlined.Apps,
    ),
    MODULES(
        id = "modules",
        route = ModulesDestination,
        routeClass = ModulesDestination::class,
        labelRes = R.string.nav_modules,
        selectedIcon = Icons.Filled.Extension,
        unselectedIcon = Icons.Outlined.Extension,
    ),
    DIAGNOSTICS(
        id = "diagnostics",
        route = DiagnosticsDestination,
        routeClass = DiagnosticsDestination::class,
        labelRes = R.string.nav_diagnostics,
        selectedIcon = Icons.Filled.MonitorHeart,
        unselectedIcon = Icons.Outlined.MonitorHeart,
    ),
    SETTINGS(
        id = "settings",
        route = SettingsDestination,
        routeClass = SettingsDestination::class,
        labelRes = R.string.nav_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
    ),
    ;

    fun toNavDestination(label: String): ModLabNavDestination = ModLabNavDestination(
        id = id,
        label = label,
        selectedIcon = selectedIcon,
        unselectedIcon = unselectedIcon,
    )

    companion object {
        val START_DESTINATION: TopLevelDestination = APPS

        fun fromId(id: String): TopLevelDestination? = entries.firstOrNull { it.id == id }

        fun fromNavDestination(destination: NavDestination?): TopLevelDestination {
            if (destination == null) return START_DESTINATION
            return entries.firstOrNull { candidate ->
                destination.hierarchy.any { navDest -> navDest.hasRoute(candidate.routeClass) }
            } ?: START_DESTINATION
        }

        fun fromRouteName(routeName: String?): TopLevelDestination {
            if (routeName.isNullOrBlank()) return START_DESTINATION
            return entries.firstOrNull { candidate ->
                val qualified = candidate.routeClass.qualifiedName
                qualified != null && (routeName == qualified || routeName.startsWith("$qualified/"))
            } ?: START_DESTINATION
        }
    }
}
