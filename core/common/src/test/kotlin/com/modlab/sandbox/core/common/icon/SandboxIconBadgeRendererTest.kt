package com.modlab.sandbox.core.common.icon

import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SandboxIconBadgeRendererTest {
    @Test
    fun `computeBadgeBounds places BOTTOM_END badge in lower-right quadrant within icon bounds`() {
        val iconSize = 192
        val bounds = SandboxIconBadgeRenderer.computeBadgeBounds(iconSize, IconBadgePosition.BOTTOM_END)

        val expectedSize = iconSize * SandboxIconBadgeRenderer.BADGE_SIZE_RATIO
        val expectedInset = iconSize * SandboxIconBadgeRenderer.BADGE_INSET_RATIO
        assertEquals(expectedSize, bounds.width, EPSILON)
        assertEquals(expectedSize, bounds.height, EPSILON)
        assertEquals(iconSize - expectedInset, bounds.right, EPSILON)
        assertEquals(iconSize - expectedInset, bounds.bottom, EPSILON)
        assertEquals(iconSize - expectedInset - expectedSize, bounds.left, EPSILON)
        assertEquals(iconSize - expectedInset - expectedSize, bounds.top, EPSILON)
        assertTrue(bounds.left > iconSize / 2f)
        assertTrue(bounds.top > iconSize / 2f)
        assertTrue(bounds.right <= iconSize.toFloat())
        assertTrue(bounds.bottom <= iconSize.toFloat())
    }

    @Test
    fun `computeBadgeBounds places BOTTOM_START badge in lower-left quadrant mirroring BOTTOM_END`() {
        val iconSize = 192
        val endBounds = SandboxIconBadgeRenderer.computeBadgeBounds(iconSize, IconBadgePosition.BOTTOM_END)
        val startBounds = SandboxIconBadgeRenderer.computeBadgeBounds(iconSize, IconBadgePosition.BOTTOM_START)

        val expectedInset = iconSize * SandboxIconBadgeRenderer.BADGE_INSET_RATIO
        assertEquals(expectedInset, startBounds.left, EPSILON)
        assertEquals(endBounds.width, startBounds.width, EPSILON)
        assertEquals(endBounds.height, startBounds.height, EPSILON)
        assertEquals(endBounds.top, startBounds.top, EPSILON)
        assertEquals(endBounds.bottom, startBounds.bottom, EPSILON)
        assertEquals(iconSize - endBounds.right, startBounds.left, EPSILON)
        assertEquals(iconSize - endBounds.left, startBounds.right, EPSILON)
        assertTrue(startBounds.left >= 0f)
        assertTrue(startBounds.right < iconSize / 2f)
        assertTrue(startBounds.top > iconSize / 2f)
        assertTrue(startBounds.centerX < iconSize / 2f)
        assertTrue(endBounds.centerX > iconSize / 2f)
    }

    @Test
    fun `computeBadgeBounds scales proportionally across icon sizes and rejects non-positive size`() {
        val small = SandboxIconBadgeRenderer.computeBadgeBounds(96, IconBadgePosition.BOTTOM_END)
        val large = SandboxIconBadgeRenderer.computeBadgeBounds(192, IconBadgePosition.BOTTOM_END)

        assertEquals(small.width * 2f, large.width, EPSILON)
        assertEquals(small.height * 2f, large.height, EPSILON)
        assertEquals(small.left * 2f, large.left, EPSILON)
        assertEquals(small.top * 2f, large.top, EPSILON)

        assertThrows(IllegalArgumentException::class.java) {
            SandboxIconBadgeRenderer.computeBadgeBounds(0, IconBadgePosition.BOTTOM_END)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SandboxIconBadgeRenderer.computeBadgeBounds(-48, IconBadgePosition.BOTTOM_START)
        }
    }

    @Test
    fun `SandboxIconMemoryCache buildCacheKey distinguishes path, policy, position, style, and size`() {
        val path = "/data/user/0/host/files/icons/com.demo.png"
        val defaultPolicy = IconBadgePolicy(true, IconBadgePosition.BOTTOM_END, IconBadgeStyle.HEX_MONOGRAM)
        val defaultKey = SandboxIconMemoryCache.buildCacheKey(path, defaultPolicy, 192)
        assertEquals("$path|true|BOTTOM_END|HEX_MONOGRAM|192", defaultKey)

        val shieldKey = SandboxIconMemoryCache.buildCacheKey(
            path,
            defaultPolicy.copy(style = IconBadgeStyle.EXPRESSIVE_SHIELD),
            192,
        )
        val tonalKey = SandboxIconMemoryCache.buildCacheKey(
            path,
            defaultPolicy.copy(style = IconBadgeStyle.TONAL_LAYERS),
            192,
        )
        val startKey = SandboxIconMemoryCache.buildCacheKey(
            path,
            defaultPolicy.copy(position = IconBadgePosition.BOTTOM_START),
            192,
        )
        val disabledKey = SandboxIconMemoryCache.buildCacheKey(path, defaultPolicy.copy(enabled = false), 192)
        val smallerKey = SandboxIconMemoryCache.buildCacheKey(path, defaultPolicy, 96)

        val distinctKeys = setOf(defaultKey, startKey, disabledKey, smallerKey, shieldKey, tonalKey)
        assertEquals(6, distinctKeys.size)
    }

    @Test
    fun `SandboxBadgePathBuilder generates symmetric points within expected radius for A B E`() {
        val hex = SandboxBadgePathBuilder.computePointedHexVertices(cx = 100f, cy = 100f, radius = 30f)
        assertEquals(6, hex.size)
        assertEquals(100f, hex[0].x, EPSILON)
        assertEquals(70f, hex[0].y, EPSILON)
        assertEquals(100f, hex[3].x, EPSILON)
        assertEquals(130f, hex[3].y, EPSILON)

        val scallop = SandboxBadgePathBuilder.computeScallopPoints(
            cx = 100f,
            cy = 100f,
            baseRadius = 28f,
            amplitude = 2f,
        )
        assertEquals(96, scallop.size)
        assertTrue(scallop.all { p -> p.x in 69.9f..130.1f && p.y in 69.9f..130.1f })

        val squircle = SandboxBadgePathBuilder.computeSuperellipsePoints(cx = 100f, cy = 100f, halfSize = 28f)
        assertEquals(72, squircle.size)
        assertTrue(squircle.all { p -> p.x in 71.9f..128.1f && p.y in 71.9f..128.1f })
    }

    companion object {
        private const val EPSILON = 0.001f
    }
}
