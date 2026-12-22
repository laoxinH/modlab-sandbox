package com.modlab.sandbox.core.designsystem.motion

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Provides whether system reduced-motion ("Remove animations", `ANIMATOR_DURATION_SCALE == 0f`)
 * is active. Automatically supplied by [com.modlab.sandbox.core.designsystem.theme.ModLabTheme].
 */
val LocalModLabReducedMotion = compositionLocalOf { false }

/**
 * Resolves the platform "Remove animations" accessibility preference safely.
 */
@Composable
fun rememberSystemReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { isSystemReducedMotionEnabled(context) }
}

fun isSystemReducedMotionEnabled(context: Context): Boolean = runCatching {
    val scale = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        DEFAULT_ANIMATOR_SCALE,
    )
    scale <= REDUCED_MOTION_THRESHOLD
}.getOrDefault(false)

/**
 * Unified Material 3 Expressive motion system for ModLab Sandbox.
 *
 * Strictly derives every transition from [MaterialTheme.motionScheme] (Spatial vs Effects)
 * with zero hardcoded duration milliseconds, and degrades cleanly to instant/zero-displacement
 * transitions when [LocalModLabReducedMotion] is active.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object ModLabMotion {
    private const val TAB_INITIAL_SCALE = 0.985f
    private const val TAB_SLIDE_DIVISOR = 24
    private const val STEP_SLIDE_DIVISOR = 6
    private const val CONTENT_SWAP_SCALE = 0.98f
    private const val CHEVRON_COLLAPSED_DEG = 0f
    private const val CHEVRON_EXPANDED_DEG = 180f

    @Composable
    fun spatialFloatSpec(fast: Boolean = false): FiniteAnimationSpec<Float> = if (LocalModLabReducedMotion.current) {
        snap()
    } else if (fast) {
        MaterialTheme.motionScheme.fastSpatialSpec()
    } else {
        MaterialTheme.motionScheme.defaultSpatialSpec()
    }

    @Composable
    fun effectsFloatSpec(fast: Boolean = false): FiniteAnimationSpec<Float> = if (LocalModLabReducedMotion.current) {
        snap()
    } else if (fast) {
        MaterialTheme.motionScheme.fastEffectsSpec()
    } else {
        MaterialTheme.motionScheme.defaultEffectsSpec()
    }

    @Composable
    fun listItemPlacementSpec(): FiniteAnimationSpec<IntOffset> = if (LocalModLabReducedMotion.current) {
        snap()
    } else {
        MaterialTheme.motionScheme.defaultSpatialSpec()
    }

    @Composable
    fun listItemFadeSpec(): FiniteAnimationSpec<Float> = if (LocalModLabReducedMotion.current) {
        snap()
    } else {
        MaterialTheme.motionScheme.fastEffectsSpec()
    }

    /**
     * Top-level Tab enter transition: subtle fade + directional micro-slide (or micro-scale when
     * [direction] == 0). Degrades to [EnterTransition.None] under reduced motion.
     */
    fun tabEnterTransition(motionScheme: MotionScheme, reducedMotion: Boolean, direction: Int = 0): EnterTransition {
        if (reducedMotion) return EnterTransition.None
        val fade = fadeIn(animationSpec = motionScheme.fastEffectsSpec())
        return if (direction == 0) {
            fade + scaleIn(
                initialScale = TAB_INITIAL_SCALE,
                animationSpec = motionScheme.fastSpatialSpec(),
            )
        } else {
            val sign = if (direction > 0) 1 else -1
            fade + slideInHorizontally(
                animationSpec = motionScheme.fastSpatialSpec(),
                initialOffsetX = { fullWidth -> sign * (fullWidth / TAB_SLIDE_DIVISOR) },
            )
        }
    }

    /**
     * Top-level Tab exit transition paired with [tabEnterTransition].
     */
    fun tabExitTransition(motionScheme: MotionScheme, reducedMotion: Boolean, direction: Int = 0): ExitTransition {
        if (reducedMotion) return ExitTransition.None
        val fade = fadeOut(animationSpec = motionScheme.fastEffectsSpec())
        return if (direction == 0) {
            fade
        } else {
            val sign = if (direction > 0) -1 else 1
            fade + slideOutHorizontally(
                animationSpec = motionScheme.fastSpatialSpec(),
                targetOffsetX = { fullWidth -> sign * (fullWidth / TAB_SLIDE_DIVISOR) },
            )
        }
    }

    /**
     * View-mode & state swap transform (e.g., Apps List <-> Grid, Installer states, Badge preview).
     */
    fun contentSwapTransform(motionScheme: MotionScheme, reducedMotion: Boolean): ContentTransform =
        if (reducedMotion) {
            EnterTransition.None togetherWith ExitTransition.None
        } else {
            (
                fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
                    scaleIn(
                        initialScale = CONTENT_SWAP_SCALE,
                        animationSpec = motionScheme.fastSpatialSpec(),
                    )
                ) togetherWith fadeOut(animationSpec = motionScheme.fastEffectsSpec())
        }

    /**
     * Multi-step directional slide + fade transform (used in First-Run Onboarding steps).
     */
    fun stepSlideTransform(motionScheme: MotionScheme, reducedMotion: Boolean, forward: Boolean): ContentTransform {
        if (reducedMotion) return EnterTransition.None togetherWith ExitTransition.None
        val sign = if (forward) 1 else -1
        val enter = fadeIn(animationSpec = motionScheme.defaultEffectsSpec()) +
            slideInHorizontally(
                animationSpec = motionScheme.defaultSpatialSpec(),
                initialOffsetX = { width -> sign * (width / STEP_SLIDE_DIVISOR) },
            )
        val exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()) +
            slideOutHorizontally(
                animationSpec = motionScheme.defaultSpatialSpec(),
                targetOffsetX = { width -> -sign * (width / STEP_SLIDE_DIVISOR) },
            )
        return enter togetherWith exit
    }

    /**
     * Collapsible section expand transition (Settings developer section, badge preview, banners).
     */
    fun expandSection(motionScheme: MotionScheme, reducedMotion: Boolean): EnterTransition = if (reducedMotion) {
        EnterTransition.None
    } else {
        val spatialSpec: FiniteAnimationSpec<IntSize> = motionScheme.defaultSpatialSpec()
        expandVertically(animationSpec = spatialSpec) +
            fadeIn(animationSpec = motionScheme.defaultEffectsSpec())
    }

    /**
     * Collapsible section collapse transition paired with [expandSection].
     */
    fun collapseSection(motionScheme: MotionScheme, reducedMotion: Boolean): ExitTransition = if (reducedMotion) {
        ExitTransition.None
    } else {
        val spatialSpec: FiniteAnimationSpec<IntSize> = motionScheme.defaultSpatialSpec()
        shrinkVertically(animationSpec = spatialSpec) +
            fadeOut(animationSpec = motionScheme.defaultEffectsSpec())
    }

    /**
     * Unified chevron rotation angle (`0f` collapsed -> `180f` expanded) with reduced-motion fallback.
     */
    @Composable
    fun animateChevronRotationAsState(expanded: Boolean, label: String = "ChevronRotation"): State<Float> =
        animateFloatAsState(
            targetValue = if (expanded) CHEVRON_EXPANDED_DEG else CHEVRON_COLLAPSED_DEG,
            animationSpec = spatialFloatSpec(fast = true),
            label = label,
        )
}

private const val DEFAULT_ANIMATOR_SCALE = 1f
private const val REDUCED_MOTION_THRESHOLD = 0.001f
