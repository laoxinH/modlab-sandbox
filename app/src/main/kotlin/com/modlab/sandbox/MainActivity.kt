package com.modlab.sandbox

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.navigation.ModLabApp
import com.modlab.sandbox.onboarding.OnboardingScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var sandboxAppController: SandboxAppController

    private val viewModel: MainActivityViewModel by viewModels()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        splashScreen.setKeepOnScreenCondition { viewModel.uiState.value.shouldKeepSplashScreen }
        enableEdgeToEdge()

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val darkTheme = uiState.resolveDarkTheme(isSystemInDarkTheme())

            DisposableEffect(darkTheme) {
                val barStyle = SystemBarStyle.auto(
                    lightScrim = Color.TRANSPARENT,
                    darkScrim = Color.TRANSPARENT,
                ) { darkTheme }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                onDispose {}
            }

            ModLabTheme(
                darkTheme = darkTheme,
                dynamicColor = uiState.useDynamicColor,
            ) {
                val motionScheme = MaterialTheme.motionScheme
                val reducedMotion = LocalModLabReducedMotion.current
                AnimatedContent(
                    targetState = uiState.needsOnboarding,
                    transitionSpec = { ModLabMotion.contentSwapTransform(motionScheme, reducedMotion) },
                    label = "MainAppOnboardingSwap",
                ) { showOnboarding ->
                    if (showOnboarding) {
                        OnboardingScreen(
                            onComplete = viewModel::completeOnboarding,
                            onDeclineAndExit = ::finishAffinity,
                        )
                    } else {
                        ModLabApp(onTryResumeRunningApp = sandboxAppController::tryBringRunningTaskToFront)
                    }
                }
            }
        }
    }
}
