package com.modlab.sandbox.navigation

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import com.modlab.sandbox.R
import com.modlab.sandbox.core.designsystem.components.ModLabNavDestination
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import kotlinx.serialization.Serializable
import kotlin.reflect.KClass

@Serializable
data object AppsDestination

@Serializable
data object ModulesDestination

@Serializable
data class DiagnosticsDestination(val moduleFilter: String? = null)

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
        selectedIcon = ModLabIcons.NavAppsFilled,
        unselectedIcon = ModLabIcons.NavAppsOutlined,
    ),
    MODULES(
        id = "modules",
        route = ModulesDestination,
        routeClass = ModulesDestination::class,
        labelRes = R.string.nav_modules,
        selectedIcon = ModLabIcons.NavExtensionFilled,
        unselectedIcon = ModLabIcons.NavExtensionOutlined,
    ),
    DIAGNOSTICS(
        id = "diagnostics",
        route = DiagnosticsDestination(),
        routeClass = DiagnosticsDestination::class,
        labelRes = R.string.nav_diagnostics,
        selectedIcon = ModLabIcons.NavMonitorHeartFilled,
        unselectedIcon = ModLabIcons.NavMonitorHeartOutlined,
    ),
    SETTINGS(
        id = "settings",
        route = SettingsDestination,
        routeClass = SettingsDestination::class,
        labelRes = R.string.nav_settings,
        selectedIcon = ModLabIcons.NavSettingsFilled,
        unselectedIcon = ModLabIcons.NavSettingsOutlined,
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
                qualified != null && (
                    routeName == qualified ||
                        routeName.startsWith("$qualified/") ||
                        routeName.startsWith("$qualified?")
                    )
            } ?: START_DESTINATION
        }
    }
}
