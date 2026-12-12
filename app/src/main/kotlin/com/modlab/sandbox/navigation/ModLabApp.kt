package com.modlab.sandbox.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.modlab.sandbox.core.designsystem.components.ModLabAdaptiveNavigationScaffold
import com.modlab.sandbox.feature.apps.AppsRoute
import com.modlab.sandbox.feature.diagnostics.DiagnosticsRoute
import com.modlab.sandbox.feature.modules.ModulesRoute
import com.modlab.sandbox.feature.settings.SettingsRoute

@Composable
fun ModLabApp(modifier: Modifier = Modifier, navController: NavHostController = rememberNavController()) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = TopLevelDestination.fromNavDestination(backStackEntry?.destination)
    val navDestinations = TopLevelDestination.entries.map { destination ->
        destination.toNavDestination(label = stringResource(destination.labelRes))
    }

    val navigateToTopLevel: (TopLevelDestination) -> Unit = { target ->
        navController.navigateToTopLevelDestination(target)
    }
    val navigateToDiagnostics: () -> Unit = {
        navigateToTopLevel(TopLevelDestination.DIAGNOSTICS)
    }

    ModLabAdaptiveNavigationScaffold(
        destinations = navDestinations,
        selectedId = currentDestination.id,
        onSelect = { id ->
            TopLevelDestination.fromId(id)?.let(navigateToTopLevel)
        },
        modifier = modifier.fillMaxSize(),
    ) {
        ModLabNavHost(
            navController = navController,
            onNavigateToDiagnostics = navigateToDiagnostics,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun ModLabNavHost(
    navController: NavHostController,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = AppsDestination,
        modifier = modifier,
    ) {
        composable<AppsDestination> {
            AppsRoute(onNavigateToDiagnostics = onNavigateToDiagnostics)
        }
        composable<ModulesDestination> {
            ModulesRoute(onNavigateToDiagnostics = onNavigateToDiagnostics)
        }
        composable<DiagnosticsDestination> {
            DiagnosticsRoute()
        }
        composable<SettingsDestination> {
            SettingsRoute(onNavigateToDiagnostics = onNavigateToDiagnostics)
        }
    }
}

internal fun NavHostController.navigateToTopLevelDestination(destination: TopLevelDestination) {
    navigate(destination.route) {
        popUpTo(graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}
