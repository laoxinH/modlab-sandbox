package com.modlab.sandbox.core.designsystem.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * Pure Kotlin [ImageVector] definitions for top-level navigation icons so non-composable
 * destinations (e.g. `TopLevelDestination`) can reference them without `material-icons-extended`.
 */
internal object ModLabNavIcons {
    val AppsFilled: ImageVector by lazy {
        buildNavVector(
            name = "ModLabNav.AppsFilled",
            paths = listOf(APPS_PATH),
        )
    }

    val AppsOutlined: ImageVector by lazy {
        buildNavVector(
            name = "ModLabNav.AppsOutlined",
            paths = listOf(APPS_PATH),
        )
    }

    val ExtensionFilled: ImageVector by lazy {
        buildNavVector(
            name = "ModLabNav.ExtensionFilled",
            paths = listOf(
                "M20.5,11H19V7c0,-1.1,-0.9,-2,-2,-2h-4V3.5C13,2.12,11.88,1,10.5,1S8,2.12,8,3.5V5H4" +
                    "c-1.1,0,-1.99,0.9,-1.99,2v3.8H3.5c1.49,0,2.7,1.21,2.7,2.7s-1.21,2.7,-2.7,2.7" +
                    "H2V20c0,1.1,0.9,2,2,2h3.8v-1.5c0,-1.49,1.21,-2.7,2.7,-2.7" +
                    "c1.49,0,2.7,1.21,2.7,2.7V22H17c1.1,0,2,-0.9,2,-2v-4h1.5" +
                    "c1.38,0,2.5,-1.12,2.5,-2.5S21.88,11,20.5,11Z",
            ),
        )
    }

    val ExtensionOutlined: ImageVector by lazy {
        buildNavVector(
            name = "ModLabNav.ExtensionOutlined",
            paths = listOf(
                "M10.5,4.5c0.28,0,0.5,0.22,0.5,0.5v2h6v6h2c0.28,0,0.5,0.22,0.5,0.5s-0.22,0.5,-0.5,0.5" +
                    "h-2v6h-2.12c-0.68,-1.75,-2.39,-3,-4.38,-3s-3.7,1.25,-4.38,3H4v-2.12" +
                    "c1.75,-0.68,3,-2.39,3,-4.38c0,-1.99,-1.24,-3.7,-2.99,-4.38L4,7h6V5" +
                    "c0,-0.28,0.22,-0.5,0.5,-0.5m0,-2C9.12,2.5,8,3.62,8,5H4" +
                    "c-1.1,0,-1.99,0.9,-1.99,2v3.8h0.29c1.49,0,2.7,1.21,2.7,2.7" +
                    "s-1.21,2.7,-2.7,2.7H2V20c0,1.1,0.9,2,2,2h3.8v-0.3c0,-1.49,1.21,-2.7,2.7,-2.7" +
                    "s2.7,1.21,2.7,2.7v0.3H17c1.1,0,2,-0.9,2,-2v-4c1.38,0,2.5,-1.12,2.5,-2.5" +
                    "S20.38,11,19,11V7c0,-1.1,-0.9,-2,-2,-2h-4c0,-1.38,-1.12,-2.5,-2.5,-2.5Z",
            ),
        )
    }

    val MonitorHeartFilled: ImageVector by lazy {
        buildNavVector(
            name = "ModLabNav.MonitorHeartFilled",
            paths = listOf(
                "M15.11,12.45L14,10.24l-3.11,6.21C10.73,16.79,10.38,17,10,17" +
                    "s-0.73,-0.21,-0.89,-0.55L7.38,13H2v5c0,1.1,0.9,2,2,2h16" +
                    "c1.1,0,2,-0.9,2,-2v-5h-6C15.62,13,15.27,12.79,15.11,12.45Z",
                "M20,4H4C2.9,4,2,4.9,2,6v5h6c0.38,0,0.73,0.21,0.89,0.55L10,13.76" +
                    "l3.11,-6.21c0.34,-0.68,1.45,-0.68,1.79,0L16.62,11H22V6C22,4.9,21.1,4,20,4Z",
            ),
        )
    }

    val MonitorHeartOutlined: ImageVector by lazy {
        buildNavVector(
            name = "ModLabNav.MonitorHeartOutlined",
            paths = listOf(
                "M20,4H4C2.9,4,2,4.9,2,6v3h2V6h16v3h2V6C22,4.9,21.1,4,20,4Z",
                "M20,18H4v-3H2v3c0,1.1,0.9,2,2,2h16c1.1,0,2,-0.9,2,-2v-3h-2V18Z",
                "M14.89,7.55c-0.34,-0.68,-1.45,-0.68,-1.79,0L10,13.76l-1.11,-2.21" +
                    "C8.72,11.21,8.38,11,8,11H2v2h5.38l1.72,3.45C9.28,16.79,9.62,17,10,17" +
                    "s0.72,-0.21,0.89,-0.55L14,10.24l1.11,2.21C15.28,12.79,15.62,13,16,13" +
                    "h6v-2h-5.38L14.89,7.55Z",
            ),
        )
    }

    private fun buildNavVector(name: String, paths: List<String>): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = ICON_SIZE_DP.dp,
        defaultHeight = ICON_SIZE_DP.dp,
        viewportWidth = VIEWPORT_SIZE,
        viewportHeight = VIEWPORT_SIZE,
    ).apply {
        val fill = SolidColor(Color.Black)
        paths.forEach { pathData ->
            addPath(
                pathData = PathParser().parsePathString(pathData).toNodes(),
                pathFillType = PathFillType.NonZero,
                fill = fill,
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
            )
        }
    }.build()

    private const val ICON_SIZE_DP = 24
    private const val VIEWPORT_SIZE = 24f
    private const val APPS_PATH =
        "M4,8h4L8,4L4,4v4ZM10,20h4v-4h-4v4ZM4,20h4v-4L4,16v4ZM4,14h4v-4L4,10v4Z" +
            "M10,14h4v-4h-4v4ZM16,4v4h4L20,4h-4ZM10,8h4L14,4h-4v4ZM16,14h4v-4h-4v4ZM16,20h4v-4h-4v4Z"
}
