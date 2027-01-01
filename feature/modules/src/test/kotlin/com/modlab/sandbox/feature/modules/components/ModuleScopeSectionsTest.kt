package com.modlab.sandbox.feature.modules.components

import com.modlab.sandbox.core.testing.TestFixtures
import com.modlab.sandbox.feature.modules.ScopeEditorState
import com.modlab.sandbox.feature.modules.ScopeTargetKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModuleScopeSectionsTest {
    @Test
    fun `deduplicates recommended instances from otherApps and tracks unimported packages`() {
        val module = TestFixtures.xposedModule("com.xp.mod", "Mod").copy(
            defaultScopes = listOf("com.target.a", "com.target.unimported", "com.target.a"),
            staticScope = false,
        )
        val appA0 = TestFixtures.virtualApp("com.target.a", "Alpha", userId = 0)
        val appA1 = TestFixtures.virtualApp("com.target.a", "Alpha", userId = 1, displayAlias = "工作号")
        val appB = TestFixtures.virtualApp("com.target.b", "Beta", userId = 0)
        val editor = ScopeEditorState(
            module = module,
            selectedTargets = setOf(ScopeTargetKey("com.target.a", 0)),
        )

        val sections = buildScopeSections(editor, listOf(appA0, appA1, appB))

        assertTrue(sections.hasRecommendedGroup)
        assertEquals(
            listOf("rec_app_com.target.a:0", "rec_app_com.target.a:1", "rec_pkg_com.target.unimported"),
            sections.recommendedItems.map { it.key },
        )
        assertEquals(listOf("com.target.b:0"), sections.otherApps.map { it.instanceKey })
        assertEquals(
            setOf(ScopeTargetKey("com.target.a", 0), ScopeTargetKey("com.target.a", 1)),
            sections.importedRecommendedKeys,
        )
        assertFalse(sections.allRecommendedImportedSelected)

        val allSelectedEditor = editor.copy(
            selectedTargets = setOf(ScopeTargetKey("com.target.a", 0), ScopeTargetKey("com.target.a", 1)),
        )
        assertTrue(buildScopeSections(allSelectedEditor, listOf(appA0, appA1, appB)).allRecommendedImportedSelected)
    }

    @Test
    fun `filters both recommended items and other apps by search query`() {
        val module = TestFixtures.xposedModule("com.xp.mod", "Mod").copy(
            defaultScopes = listOf("com.target.hongguo", "com.missing.bili"),
        )
        val hongguo = TestFixtures.virtualApp("com.target.hongguo", "红果免费短剧")
        val other = TestFixtures.virtualApp("com.other.bili", "哔哩哔哩")

        val matchBili = buildScopeSections(
            ScopeEditorState(module = module, searchQuery = "bili"),
            listOf(hongguo, other),
        )
        assertEquals(listOf("rec_pkg_com.missing.bili"), matchBili.recommendedItems.map { it.key })
        assertEquals(listOf("com.other.bili:0"), matchBili.otherApps.map { it.instanceKey })

        val matchAlias = buildScopeSections(
            ScopeEditorState(module = module, searchQuery = "短剧"),
            listOf(hongguo, other),
        )
        assertEquals(listOf("rec_app_com.target.hongguo:0"), matchAlias.recommendedItems.map { it.key })
        assertTrue(matchAlias.otherApps.isEmpty())
    }

    @Test
    fun `places all apps directly in otherApps when module has no recommended scopes`() {
        val module = TestFixtures.xposedModule("com.xp.plain", "Plain").copy(defaultScopes = emptyList())
        val appA = TestFixtures.virtualApp("com.a", "A")
        val appB = TestFixtures.virtualApp("com.b", "B")

        val sections = buildScopeSections(ScopeEditorState(module = module), listOf(appA, appB))

        assertFalse(sections.hasRecommendedGroup)
        assertTrue(sections.recommendedItems.isEmpty())
        assertEquals(listOf("com.a:0", "com.b:0"), sections.otherApps.map { it.instanceKey })
        assertFalse(sections.allRecommendedImportedSelected)
    }
}
