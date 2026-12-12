package com.modlab.sandbox.core.common.icon

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition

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
 * Pure Android [Bitmap]/[Canvas] compositor for the ModLab sandbox corner badge.
 *
 * Shared across `feature:apps` (app list), `engine:sandbox` (`TaskDescription`),
 * and `app` (desktop shortcuts and launch splash) to guarantee visual consistency.
 */
object SandboxIconBadgeRenderer {
    const val DEFAULT_OUTPUT_SIZE_PX = 192
    internal const val BADGE_SIZE_RATIO = 0.34f
    internal const val BADGE_INSET_RATIO = 0.03f

    private const val BADGE_CORNER_RADIUS_RATIO = 0.34f
    private const val BADGE_STROKE_RATIO = 0.11f
    private const val INNER_RADIUS_STROKE_FACTOR = 0.65f
    private const val GLYPH_PADDING_X_RATIO = 0.25f
    private const val GLYPH_PADDING_Y_RATIO = 0.27f
    private const val GLYPH_VALLEY_RATIO = 0.56f
    private const val GLYPH_STROKE_RATIO = 0.15f

    private const val BADGE_RING_COLOR = 0xFFF8F9FA.toInt()
    private const val BADGE_FILL_START_COLOR = 0xFF2855B8.toInt()
    private const val BADGE_FILL_END_COLOR = 0xFF006A6A.toInt()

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
            drawBadge(Canvas(output), bounds)
        }
        return output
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

    private fun drawBadge(canvas: Canvas, bounds: BadgeRect) {
        val diameter = bounds.width
        val outerRadius = diameter * BADGE_CORNER_RADIUS_RATIO
        val strokeWidth = diameter * BADGE_STROKE_RATIO
        val outerRect = RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = BADGE_RING_COLOR
        }
        canvas.drawRoundRect(outerRect, outerRadius, outerRadius, ringPaint)

        val innerRect = RectF(
            outerRect.left + strokeWidth,
            outerRect.top + strokeWidth,
            outerRect.right - strokeWidth,
            outerRect.bottom - strokeWidth,
        )
        val innerRadius = (outerRadius - strokeWidth * INNER_RADIUS_STROKE_FACTOR).coerceAtLeast(0f)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                innerRect.left,
                innerRect.top,
                innerRect.right,
                innerRect.bottom,
                BADGE_FILL_START_COLOR,
                BADGE_FILL_END_COLOR,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(innerRect, innerRadius, innerRadius, fillPaint)
        drawMonogramGlyph(canvas, innerRect)
    }

    private fun drawMonogramGlyph(canvas: Canvas, innerRect: RectF) {
        val padX = innerRect.width() * GLYPH_PADDING_X_RATIO
        val padY = innerRect.height() * GLYPH_PADDING_Y_RATIO
        val left = innerRect.left + padX
        val right = innerRect.right - padX
        val top = innerRect.top + padY
        val bottom = innerRect.bottom - padY
        val valleyY = top + (bottom - top) * GLYPH_VALLEY_RATIO

        val path = Path().apply {
            moveTo(left, bottom)
            lineTo(left, top)
            lineTo(innerRect.centerX(), valleyY)
            lineTo(right, top)
            lineTo(right, bottom)
        }
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = innerRect.width() * GLYPH_STROKE_RATIO
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, glyphPaint)
    }
}
