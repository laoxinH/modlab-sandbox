package com.modlab.sandbox.core.common.icon

import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

internal data class BadgePoint(val x: Float, val y: Float)

/**
 * Pure geometric point generators and Android [Path] builders for the three selectable
 * ModLab Expressive sandbox icon badges (Plans A, B, and E).
 */
internal object SandboxBadgePathBuilder {
    private const val HEX_VERTEX_COUNT = 6
    private const val HEX_START_ANGLE_RAD = -PI / 2.0
    private const val HEX_CORNER_FRACTION = 0.24f
    private const val SCALLOP_LOBES = 8
    private const val SCALLOP_SAMPLES = 96
    private const val SUPERELLIPSE_SAMPLES = 72
    private const val SUPERELLIPSE_EXPONENT = 4.2f

    fun computePointedHexVertices(cx: Float, cy: Float, radius: Float): List<BadgePoint> = List(HEX_VERTEX_COUNT) { i ->
        val angle = HEX_START_ANGLE_RAD + i * (2.0 * PI / HEX_VERTEX_COUNT)
        BadgePoint(
            x = cx + radius * cos(angle).toFloat(),
            y = cy + radius * sin(angle).toFloat(),
        )
    }

    fun buildRoundedHexPath(cx: Float, cy: Float, radius: Float, cornerFraction: Float = HEX_CORNER_FRACTION): Path {
        val vertices = computePointedHexVertices(cx, cy, radius)
        val path = Path()
        for (i in vertices.indices) {
            val prev = vertices[(i + vertices.size - 1) % vertices.size]
            val curr = vertices[i]
            val next = vertices[(i + 1) % vertices.size]
            val startX = curr.x + (prev.x - curr.x) * cornerFraction
            val startY = curr.y + (prev.y - curr.y) * cornerFraction
            val endX = curr.x + (next.x - curr.x) * cornerFraction
            val endY = curr.y + (next.y - curr.y) * cornerFraction
            if (i == 0) path.moveTo(startX, startY) else path.lineTo(startX, startY)
            path.quadTo(curr.x, curr.y, endX, endY)
        }
        path.close()
        return path
    }

    /**
     * Builds a bold solid geometric `M` polygon centered slightly below the cyan lab dot.
     */
    fun buildGeometricMonogramPath(cx: Float, cy: Float, diameter: Float): Path {
        val halfW = diameter * 0.245f
        val topY = cy - diameter * 0.145f
        val bottomY = cy + diameter * 0.195f
        val stemW = diameter * 0.088f
        val outerValleyY = cy + diameter * 0.08f
        val innerValleyY = cy - diameter * 0.03f
        val innerWingOffset = stemW * 0.92f
        return Path().apply {
            moveTo(cx - halfW, bottomY)
            lineTo(cx - halfW, topY)
            lineTo(cx - halfW + innerWingOffset, topY)
            lineTo(cx, innerValleyY)
            lineTo(cx + halfW - innerWingOffset, topY)
            lineTo(cx + halfW, topY)
            lineTo(cx + halfW, bottomY)
            lineTo(cx + halfW - stemW, bottomY)
            lineTo(cx + halfW - stemW, topY + diameter * 0.135f)
            lineTo(cx, outerValleyY)
            lineTo(cx - halfW + stemW, topY + diameter * 0.135f)
            lineTo(cx - halfW + stemW, bottomY)
            close()
        }
    }

    fun computeScallopPoints(
        cx: Float,
        cy: Float,
        baseRadius: Float,
        amplitude: Float,
        lobes: Int = SCALLOP_LOBES,
        samples: Int = SCALLOP_SAMPLES,
    ): List<BadgePoint> = List(samples) { i ->
        val theta = i * (2.0 * PI / samples)
        val r = baseRadius + amplitude * cos(lobes * theta).toFloat()
        BadgePoint(
            x = cx + r * cos(theta).toFloat(),
            y = cy + r * sin(theta).toFloat(),
        )
    }

    fun buildScallopPath(cx: Float, cy: Float, baseRadius: Float, amplitude: Float): Path =
        buildClosedPolygonPath(computeScallopPoints(cx, cy, baseRadius, amplitude))

    fun buildShieldPath(cx: Float, cy: Float, diameter: Float): Path {
        val halfW = diameter * 0.215f
        val topY = cy - diameter * 0.23f
        val shoulderY = cy - diameter * 0.155f
        val midY = cy + diameter * 0.045f
        val tipY = cy + diameter * 0.245f
        return Path().apply {
            moveTo(cx, topY)
            cubicTo(
                cx + halfW * 0.52f,
                topY + diameter * 0.015f,
                cx + halfW * 0.86f,
                shoulderY - diameter * 0.02f,
                cx + halfW,
                shoulderY,
            )
            lineTo(cx + halfW, midY)
            cubicTo(cx + halfW * 0.96f, cy + diameter * 0.155f, cx + halfW * 0.36f, tipY - diameter * 0.02f, cx, tipY)
            cubicTo(
                cx - halfW * 0.36f,
                tipY - diameter * 0.02f,
                cx - halfW * 0.96f,
                cy + diameter * 0.155f,
                cx - halfW,
                midY,
            )
            lineTo(cx - halfW, shoulderY)
            cubicTo(
                cx - halfW * 0.86f,
                shoulderY - diameter * 0.02f,
                cx - halfW * 0.52f,
                topY + diameter * 0.015f,
                cx,
                topY,
            )
            close()
        }
    }

    fun buildDiamondPath(cx: Float, cy: Float, halfW: Float, halfH: Float): Path = Path().apply {
        moveTo(cx, cy - halfH)
        lineTo(cx + halfW, cy)
        lineTo(cx, cy + halfH)
        lineTo(cx - halfW, cy)
        close()
    }

    fun computeSuperellipsePoints(
        cx: Float,
        cy: Float,
        halfSize: Float,
        exponent: Float = SUPERELLIPSE_EXPONENT,
        samples: Int = SUPERELLIPSE_SAMPLES,
    ): List<BadgePoint> {
        val power = 2.0f / exponent
        return List(samples) { i ->
            val theta = i * (2.0 * PI / samples)
            val cosT = cos(theta).toFloat()
            val sinT = sin(theta).toFloat()
            BadgePoint(
                x = cx + sign(cosT) * abs(cosT).pow(power) * halfSize,
                y = cy + sign(sinT) * abs(sinT).pow(power) * halfSize,
            )
        }
    }

    fun buildSuperellipsePath(cx: Float, cy: Float, halfSize: Float): Path =
        buildClosedPolygonPath(computeSuperellipsePoints(cx, cy, halfSize))

    private fun buildClosedPolygonPath(points: List<BadgePoint>): Path = Path().apply {
        if (points.isEmpty()) return@apply
        moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) {
            lineTo(points[i].x, points[i].y)
        }
        close()
    }
}
