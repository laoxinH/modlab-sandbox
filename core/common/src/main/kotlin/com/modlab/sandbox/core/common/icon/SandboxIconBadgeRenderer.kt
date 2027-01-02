package com.modlab.sandbox.core.common.icon

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle

/**
 * Pure JVM geometric bounds for the composited sandbox icon badge inside a square icon canvas.
 */
data class BadgeRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float
        get() = right - left

    val height: Float
        get() = bottom - top

    val centerX: Float
        get() = (left + right) / 2f

    val centerY: Float
        get() = (top + bottom) / 2f
}

/**
 * Pure Android [Bitmap]/[Canvas] compositor for the ModLab Expressive sandbox corner badges.
 *
 * Shared 1:1 across `feature:apps` (app list & fallback), `feature:settings` (live preview),
 * `engine:sandbox` (`TaskDescription`), and `app` (desktop shortcuts and launch splash).
 */
object SandboxIconBadgeRenderer {
    const val DEFAULT_OUTPUT_SIZE_PX = 192
    internal const val BADGE_SIZE_RATIO = 0.34f
    internal const val BADGE_INSET_RATIO = 0.03f

    private const val OUTER_CONTOUR_SCALE = 0.455f
    private const val INNER_RING_RATIO = 0.84f
    private const val SHADOW_RADIUS_RATIO = 0.055f
    private const val SHADOW_DY_RATIO = 0.025f

    private const val WHITE_RING_COLOR = 0xFFFFFFFF.toInt()
    private const val SHADOW_COLOR = 0x42000000

    // Plan A: HEX_MONOGRAM
    private const val HEX_GRAD_START = 0xFF2F6BFF.toInt()
    private const val HEX_GRAD_MID = 0xFF2146A8.toInt()
    private const val HEX_GRAD_END = 0xFF0E7490.toInt()
    private const val HEX_GLYPH_TOP = 0xFFFFFFFF.toInt()
    private const val HEX_GLYPH_BOTTOM = 0xFFD8F3FF.toInt()
    private const val HEX_DOT_COLOR = 0xFF7DE8FF.toInt()

    // Plan B: EXPRESSIVE_SHIELD
    private const val SCALLOP_GRAD_START = 0xFF3B6BF5.toInt()
    private const val SCALLOP_GRAD_END = 0xFF5B42B8.toInt()
    private const val SHIELD_CORE_COLOR = 0xFF2855B8.toInt()
    private const val SCALLOP_AMPLITUDE_RATIO = 0.075f

    // Plan E: TONAL_LAYERS
    private const val TONAL_CONTAINER_COLOR = 0xFFD9E2FF.toInt()
    private const val TONAL_BACK_SQUARE_COLOR = 0x732855B8
    private const val TONAL_FRONT_SQUARE_COLOR = 0xFF001F5C.toInt()
    private const val TONAL_CENTER_DOT_COLOR = 0xFF67E8F9.toInt()

    /**
     * Computes exact pixel bounds for the corner badge inside a square icon of [iconSizePx].
     */
    fun computeBadgeBounds(iconSizePx: Int, position: IconBadgePosition): BadgeRect {
        require(iconSizePx > 0) { "iconSizePx must be positive, was $iconSizePx" }
        val size = iconSizePx.toFloat()
        val badgeDiameter = size * BADGE_SIZE_RATIO
        val inset = size * BADGE_INSET_RATIO
        val bottom = size - inset
        val top = bottom - badgeDiameter
        val left = when (position) {
            IconBadgePosition.BOTTOM_END -> size - inset - badgeDiameter
            IconBadgePosition.BOTTOM_START -> inset
        }
        return BadgeRect(
            left = left,
            top = top,
            right = left + badgeDiameter,
            bottom = bottom,
        )
    }

    /**
     * Renders [source] scaled into a new [outputSizePx]x[outputSizePx] ARGB_8888 bitmap,
     * optionally compositing the ModLab sandbox badge according to [policy].
     *
     * Never mutates [source].
     */
    fun render(source: Bitmap, policy: IconBadgePolicy, outputSizePx: Int = DEFAULT_OUTPUT_SIZE_PX): Bitmap {
        require(outputSizePx > 0) { "outputSizePx must be positive, was $outputSizePx" }
        val output = scaleSourceToMutableBitmap(source, outputSizePx)
        if (policy.enabled) {
            val bounds = computeBadgeBounds(outputSizePx, policy.position)
            drawBadge(Canvas(output), bounds, policy.style)
        }
        return output
    }

    /**
     * Draws the selected [style] badge directly into [canvas] inside [bounds].
     */
    fun drawBadge(canvas: Canvas, bounds: BadgeRect, style: IconBadgeStyle = IconBadgeStyle.HEX_MONOGRAM) {
        when (style) {
            IconBadgeStyle.HEX_MONOGRAM -> drawHexMonogramBadge(canvas, bounds)
            IconBadgeStyle.EXPRESSIVE_SHIELD -> drawExpressiveShieldBadge(canvas, bounds)
            IconBadgeStyle.TONAL_LAYERS -> drawTonalLayersBadge(canvas, bounds)
        }
    }

    private fun drawHexMonogramBadge(canvas: Canvas, bounds: BadgeRect) {
        val cx = bounds.centerX
        val cy = bounds.centerY
        val d = bounds.width
        val outerRadius = d * OUTER_CONTOUR_SCALE
        val innerRadius = outerRadius * INNER_RING_RATIO

        canvas.drawPath(SandboxBadgePathBuilder.buildRoundedHexPath(cx, cy, outerRadius), createRingPaint(d))

        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx - innerRadius,
                cy - innerRadius,
                cx + innerRadius,
                cy + innerRadius,
                intArrayOf(HEX_GRAD_START, HEX_GRAD_MID, HEX_GRAD_END),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(SandboxBadgePathBuilder.buildRoundedHexPath(cx, cy, innerRadius), innerPaint)

        val glyphPath = SandboxBadgePathBuilder.buildGeometricMonogramPath(cx, cy, d)
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx,
                cy - d * 0.16f,
                cx,
                cy + d * 0.2f,
                HEX_GLYPH_TOP,
                HEX_GLYPH_BOTTOM,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(glyphPath, glyphPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = HEX_DOT_COLOR
        }
        canvas.drawCircle(cx, cy - d * 0.185f, d * 0.052f, dotPaint)
    }

    private fun drawExpressiveShieldBadge(canvas: Canvas, bounds: BadgeRect) {
        val cx = bounds.centerX
        val cy = bounds.centerY
        val d = bounds.width
        val outerBase = d * OUTER_CONTOUR_SCALE * 0.94f
        val innerBase = outerBase * INNER_RING_RATIO

        val outerPath = SandboxBadgePathBuilder.buildScallopPath(
            cx = cx,
            cy = cy,
            baseRadius = outerBase,
            amplitude = outerBase * SCALLOP_AMPLITUDE_RATIO,
        )
        canvas.drawPath(outerPath, createRingPaint(d))

        val innerPath = SandboxBadgePathBuilder.buildScallopPath(
            cx = cx,
            cy = cy,
            baseRadius = innerBase,
            amplitude = innerBase * SCALLOP_AMPLITUDE_RATIO,
        )
        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx - innerBase,
                cy - innerBase,
                cx + innerBase,
                cy + innerBase,
                SCALLOP_GRAD_START,
                SCALLOP_GRAD_END,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(innerPath, innerPaint)

        val shieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = WHITE_RING_COLOR
        }
        canvas.drawPath(SandboxBadgePathBuilder.buildShieldPath(cx, cy, d), shieldPaint)

        val diamondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = SHIELD_CORE_COLOR
        }
        canvas.drawPath(
            SandboxBadgePathBuilder.buildDiamondPath(cx, cy - d * 0.01f, d * 0.072f, d * 0.088f),
            diamondPaint,
        )
    }

    private fun drawTonalLayersBadge(canvas: Canvas, bounds: BadgeRect) {
        val cx = bounds.centerX
        val cy = bounds.centerY
        val d = bounds.width
        val outerHalf = d * OUTER_CONTOUR_SCALE * 0.95f
        val innerHalf = outerHalf * INNER_RING_RATIO

        canvas.drawPath(SandboxBadgePathBuilder.buildSuperellipsePath(cx, cy, outerHalf), createRingPaint(d))

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = TONAL_CONTAINER_COLOR
        }
        canvas.drawPath(SandboxBadgePathBuilder.buildSuperellipsePath(cx, cy, innerHalf), bgPaint)

        val squareSize = d * 0.30f
        val cornerRadius = d * 0.075f
        val offset = d * 0.068f
        val backRect = RectF(
            cx - squareSize / 2f - offset,
            cy - squareSize / 2f - offset,
            cx + squareSize / 2f - offset,
            cy + squareSize / 2f - offset,
        )
        val backPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = TONAL_BACK_SQUARE_COLOR
        }
        canvas.drawRoundRect(backRect, cornerRadius, cornerRadius, backPaint)

        val frontRect = RectF(
            cx - squareSize / 2f + offset,
            cy - squareSize / 2f + offset,
            cx + squareSize / 2f + offset,
            cy + squareSize / 2f + offset,
        )
        val frontPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = TONAL_FRONT_SQUARE_COLOR
        }
        canvas.drawRoundRect(frontRect, cornerRadius, cornerRadius, frontPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = TONAL_CENTER_DOT_COLOR
        }
        canvas.drawCircle(frontRect.centerX(), frontRect.centerY(), d * 0.056f, dotPaint)
    }

    private fun createRingPaint(diameter: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = WHITE_RING_COLOR
        setShadowLayer(diameter * SHADOW_RADIUS_RATIO, 0f, diameter * SHADOW_DY_RATIO, SHADOW_COLOR)
    }

    private fun scaleSourceToMutableBitmap(source: Bitmap, outputSizePx: Int): Bitmap {
        val output = Bitmap.createBitmap(outputSizePx, outputSizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val softwareSource = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            source
        }
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val destination = Rect(0, 0, outputSizePx, outputSizePx)
            canvas.drawBitmap(softwareSource, null, destination, paint)
        } finally {
            if (softwareSource !== source) {
                softwareSource.recycle()
            }
        }
        return output
    }
}
