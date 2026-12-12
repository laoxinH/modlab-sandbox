package com.modlab.sandbox.core.designsystem.icon

import androidx.compose.ui.graphics.vector.PathParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ModLabIconsTest {
    @Test
    fun `all navigation icons build valid 24dp ImageVectors`() {
        val navIcons = listOf(
            ModLabIcons.NavAppsFilled,
            ModLabIcons.NavAppsOutlined,
            ModLabIcons.NavExtensionFilled,
            ModLabIcons.NavExtensionOutlined,
            ModLabIcons.NavMonitorHeartFilled,
            ModLabIcons.NavMonitorHeartOutlined,
            ModLabIcons.NavSettingsFilled,
            ModLabIcons.NavSettingsOutlined,
        )

        assertEquals(EXPECTED_NAV_ICON_COUNT, navIcons.size)
        navIcons.forEach { icon ->
            assertEquals(EXPECTED_VIEWPORT, icon.viewportWidth)
            assertEquals(EXPECTED_VIEWPORT, icon.viewportHeight)
            assertTrue(icon.root.size > 0, "Expected non-empty vector root for ${icon.name}")
        }
    }

    @Test
    fun `all core icons resolve valid 24dp ImageVectors`() {
        val coreIcons = listOf(
            ModLabIcons.Add,
            ModLabIcons.ArrowBack,
            ModLabIcons.ArrowForward,
            ModLabIcons.Check,
            ModLabIcons.Close,
            ModLabIcons.Delete,
            ModLabIcons.Info,
            ModLabIcons.KeyboardArrowDown,
            ModLabIcons.KeyboardArrowRight,
            ModLabIcons.KeyboardArrowUp,
            ModLabIcons.MoreVert,
            ModLabIcons.PlayArrow,
            ModLabIcons.Refresh,
            ModLabIcons.Search,
            ModLabIcons.Share,
            ModLabIcons.Warning,
        )

        assertEquals(EXPECTED_CORE_ICON_COUNT, coreIcons.size)
        coreIcons.forEach { icon ->
            assertEquals(EXPECTED_VIEWPORT, icon.viewportWidth)
            assertEquals(EXPECTED_VIEWPORT, icon.viewportHeight)
            assertTrue(icon.root.size > 0, "Expected non-empty vector root for ${icon.name}")
        }
    }

    @Test
    fun `all drawable resource ids are non-zero and distinct`() {
        val allRes = ModLabIconRes.allDrawableRes
        assertEquals(EXPECTED_XML_DRAWABLE_COUNT, allRes.size)
        assertTrue(allRes.all { it != 0 }, "All generated R.drawable ids must be non-zero")
        assertEquals(
            allRes.size,
            allRes.toSet().size,
            "Every ModLabIconRes entry must map to a distinct drawable resource",
        )
    }

    @Test
    fun `every vector drawable xml parses cleanly with valid 24dp viewport and pathData`() {
        val drawableDir = File("src/main/res/drawable")
        assertTrue(drawableDir.isDirectory, "Expected drawable dir at ${drawableDir.absolutePath}")

        val xmlFiles = drawableDir
            .listFiles { file -> file.name.startsWith("ic_modlab_") && file.name.endsWith(".xml") }
            ?.sortedBy { it.name }
            .orEmpty()

        assertEquals(EXPECTED_XML_DRAWABLE_COUNT, xmlFiles.size)

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val builder = factory.newDocumentBuilder()

        xmlFiles.forEach { xmlFile ->
            val doc = builder.parse(xmlFile)
            val root = doc.documentElement
            assertEquals("vector", root.tagName, "Root must be <vector> in ${xmlFile.name}")
            assertEquals("24dp", root.getAttributeNS(ANDROID_NS, "width"), xmlFile.name)
            assertEquals("24dp", root.getAttributeNS(ANDROID_NS, "height"), xmlFile.name)
            assertEquals("24", root.getAttributeNS(ANDROID_NS, "viewportWidth"), xmlFile.name)
            assertEquals("24", root.getAttributeNS(ANDROID_NS, "viewportHeight"), xmlFile.name)

            val paths = root.getElementsByTagName("path")
            assertTrue(paths.length > 0, "Expected at least one <path> in ${xmlFile.name}")
            for (index in 0 until paths.length) {
                val pathEl = paths.item(index) as org.w3c.dom.Element
                val pathData = pathEl.getAttributeNS(ANDROID_NS, "pathData")
                assertFalse(pathData.isBlank(), "Empty pathData in ${xmlFile.name}")
                val nodes = PathParser().parsePathString(pathData).toNodes()
                assertTrue(nodes.isNotEmpty(), "PathParser returned 0 nodes in ${xmlFile.name}")
            }
        }
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        const val EXPECTED_VIEWPORT = 24f
        const val EXPECTED_NAV_ICON_COUNT = 8
        const val EXPECTED_CORE_ICON_COUNT = 16
        const val EXPECTED_XML_DRAWABLE_COUNT = 56
    }
}
