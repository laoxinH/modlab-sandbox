package com.modlab.sandbox.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.modlab.sandbox.core.designsystem.components.ModLabAdaptiveNavigationScaffold
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.diagnostics.CrashLogViewerActivity
import com.modlab.sandbox.feature.apps.AppsRoute
import com.modlab.sandbox.feature.diagnostics.DiagnosticsRoute
import com.modlab.sandbox.feature.modules.ModulesRoute
import com.modlab.sandbox.feature.settings.SettingsRoute
import com.modlab.sandbox.launch.GuestLaunchSplashActivity
import com.modlab.sandbox.shortcut.rememberShortcutBadgeSyncAction
import com.modlab.sandbox.shortcut.rememberShortcutPinAction

@Composable
fun ModLabApp(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    onTryResumeRunningApp: (String, Int) -> Boolean = { _, _ -> false },
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = TopLevelDestination.fromNavDestination(backStackEntry?.destination)
    val navDestinations = TopLevelDestination.entries.map { destination ->
        destination.toNavDestination(label = stringResource(destination.labelRes))
    }

    val context = LocalContext.current
    val navigateToTopLevel: (TopLevelDestination) -> Unit = { target ->
        navController.navigateToTopLevelDestination(target)
    }
    val navigateToDiagnostics: () -> Unit = {
        navigateToTopLevel(TopLevelDestination.DIAGNOSTICS)
    }
    val navigateToModules: () -> Unit = {
        navigateToTopLevel(TopLevelDestination.MODULES)
    }
    val navigateToModuleLogs: (String) -> Unit = { modulePackage ->
        navController.navigateToDiagnosticsLogs(modulePackage)
    }
    val requestLaunchApp: (VirtualApp) -> Unit = { app ->
        if (!onTryResumeRunningApp(app.packageName, app.userId)) {
            context.startActivity(
                GuestLaunchSplashActivity.createIntent(
                    context = context,
                    packageName = app.packageName,
                    userId = app.userId,
                    appLabel = app.label,
                    displayAlias = app.displayAlias,
                    iconPath = app.iconPath,
                ),
            )
        }
    }
    val requestViewCrashLog: (VirtualApp) -> Unit = { app ->
        context.startActivity(
            CrashLogViewerActivity.createIntent(
                context = context,
                packageName = app.packageName,
                userId = app.userId,
                appLabel = app.displayTitle,
            ),
        )
    }
    val requestViewGlobalCrashLog: () -> Unit = {
        context.startActivity(CrashLogViewerActivity.createIntent(context = context))
    }
    val requestPinShortcut: (VirtualApp, IconBadgePolicy) -> Unit = rememberShortcutPinAction(context)
    val syncShortcutsBadge: (IconBadgePolicy) -> Unit = rememberShortcutBadgeSyncAction(context)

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
            onNavigateToModules = navigateToModules,
            onOpenModuleLogs = navigateToModuleLogs,
            onRequestLaunchApp = requestLaunchApp,
            onRequestPinShortcut = requestPinShortcut,
            onRequestViewCrashLog = requestViewCrashLog,
            onRequestViewGlobalCrashLog = requestViewGlobalCrashLog,
            onIconBadgePolicyChanged = syncShortcutsBadge,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModLabNavHost(
    navController: NavHostController,
    onNavigateToDiagnostics: () -> Unit,
    onNavigateToModules: () -> Unit,
    onOpenModuleLogs: (String) -> Unit,
    onRequestLaunchApp: (VirtualApp) -> Unit,
    onRequestPinShortcut: (VirtualApp, IconBadgePolicy) -> Unit,
    onRequestViewCrashLog: (VirtualApp) -> Unit,
    onRequestViewGlobalCrashLog: () -> Unit,
    onIconBadgePolicyChanged: (IconBadgePolicy) -> Unit,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme
    val reducedMotion = LocalModLabReducedMotion.current
    NavHost(
        navController = navController,
        startDestination = AppsDestination,
        modifier = modifier,
        enterTransition = {
            val fromIdx = TopLevelDestination.fromNavDestination(initialState.destination).ordinal
            val toIdx = TopLevelDestination.fromNavDestination(targetState.destination).ordinal
            ModLabMotion.tabEnterTransition(motionScheme, reducedMotion, direction = toIdx - fromIdx)
        },
        exitTransition = {
            val fromIdx = TopLevelDestination.fromNavDestination(initialState.destination).ordinal
            val toIdx = TopLevelDestination.fromNavDestination(targetState.destination).ordinal
            ModLabMotion.tabExitTransition(motionScheme, reducedMotion, direction = toIdx - fromIdx)
        },
        popEnterTransition = {
            val fromIdx = TopLevelDestination.fromNavDestination(initialState.destination).ordinal
            val toIdx = TopLevelDestination.fromNavDestination(targetState.destination).ordinal
            ModLabMotion.tabEnterTransition(motionScheme, reducedMotion, direction = toIdx - fromIdx)
        },
        popExitTransition = {
            val fromIdx = TopLevelDestination.fromNavDestination(initialState.destination).ordinal
            val toIdx = TopLevelDestination.fromNavDestination(targetState.destination).ordinal
            ModLabMotion.tabExitTransition(motionScheme, reducedMotion, direction = toIdx - fromIdx)
        },
    ) {
        composable<AppsDestination> {
            AppsRoute(
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                onRequestLaunchApp = onRequestLaunchApp,
                onRequestPinShortcut = onRequestPinShortcut,
                onRequestViewCrashLog = onRequestViewCrashLog,
                onNavigateToModules = onNavigateToModules,
            )
        }
        composable<ModulesDestination> {
            ModulesRoute(
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                onOpenModuleLogs = onOpenModuleLogs,
                onRequestLaunchSandboxApp = onRequestLaunchApp,
            )
        }
        composable<DiagnosticsDestination> { backStackEntry ->
            val route = backStackEntry.toRoute<DiagnosticsDestination>()
            var filterConsumed by rememberSaveable(backStackEntry.id, route.moduleFilter) {
                mutableStateOf(false)
            }
            DiagnosticsRoute(
                initialModuleFilter = route.moduleFilter?.takeUnless { filterConsumed },
                onInitialModuleFilterConsumed = { filterConsumed = true },
                onRequestViewCrashLog = onRequestViewGlobalCrashLog,
            )
        }
        composable<SettingsDestination> {
            SettingsRoute(
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                onIconBadgePolicyChanged = onIconBadgePolicyChanged,
            )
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

internal fun NavHostController.navigateToDiagnosticsLogs(modulePackage: String) {
    navigate(DiagnosticsDestination(moduleFilter = modulePackage)) {
        popUpTo(graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = false
    }
}
