package com.modlab.sandbox.navigation

import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class TopLevelDestinationTest {
    @Test
    fun `defines four unique top-level destinations with APPS as start destination`() {
        val entries = TopLevelDestination.entries
        assertEquals(4, entries.size)
        assertEquals(TopLevelDestination.APPS, TopLevelDestination.START_DESTINATION)
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertEquals(entries.size, entries.map { it.route }.toSet().size)
        assertEquals(entries.size, entries.map { it.routeClass }.toSet().size)
    }

    @Test
    fun `maps ids to destinations and returns null for unknown id`() {
        assertEquals(TopLevelDestination.APPS, TopLevelDestination.fromId("apps"))
        assertEquals(TopLevelDestination.MODULES, TopLevelDestination.fromId("modules"))
        assertEquals(TopLevelDestination.DIAGNOSTICS, TopLevelDestination.fromId("diagnostics"))
        assertEquals(TopLevelDestination.SETTINGS, TopLevelDestination.fromId("settings"))
        assertNull(TopLevelDestination.fromId("unknown"))
        assertNull(TopLevelDestination.fromId(""))
    }

    @Test
    fun `maps route names including nested paths and falls back to start destination`() {
        assertEquals(
            TopLevelDestination.APPS,
            TopLevelDestination.fromRouteName(AppsDestination::class.qualifiedName),
        )
        assertEquals(
            TopLevelDestination.MODULES,
            TopLevelDestination.fromRouteName("${ModulesDestination::class.qualifiedName}/detail"),
        )
        assertEquals(
            TopLevelDestination.DIAGNOSTICS,
            TopLevelDestination.fromRouteName(DiagnosticsDestination::class.qualifiedName),
        )
        assertEquals(
            TopLevelDestination.DIAGNOSTICS,
            TopLevelDestination.fromRouteName(
                "${DiagnosticsDestination::class.qualifiedName}?moduleFilter=com.example.mod",
            ),
        )
        assertEquals(
            TopLevelDestination.SETTINGS,
            TopLevelDestination.fromRouteName(SettingsDestination::class.qualifiedName),
        )
        assertEquals(TopLevelDestination.START_DESTINATION, TopLevelDestination.fromRouteName(null))
        assertEquals(TopLevelDestination.START_DESTINATION, TopLevelDestination.fromRouteName("   "))
        assertEquals(TopLevelDestination.START_DESTINATION, TopLevelDestination.fromRouteName("com.unknown.Route"))
    }

    @Test
    fun `maps NavDestination hierarchy using type-safe route matching`() {
        mockkObject(NavDestination.Companion)
        try {
            val matchedDest: NavDestination = mockk()
            every { with(NavDestination.Companion) { matchedDest.hierarchy } } returns sequenceOf(matchedDest)
            every { with(NavDestination.Companion) { matchedDest.hasRoute(AppsDestination::class) } } returns false
            every { with(NavDestination.Companion) { matchedDest.hasRoute(ModulesDestination::class) } } returns false
            every {
                with(NavDestination.Companion) { matchedDest.hasRoute(DiagnosticsDestination::class) }
            } returns true
            every { with(NavDestination.Companion) { matchedDest.hasRoute(SettingsDestination::class) } } returns false

            assertEquals(TopLevelDestination.DIAGNOSTICS, TopLevelDestination.fromNavDestination(matchedDest))
            assertEquals(TopLevelDestination.START_DESTINATION, TopLevelDestination.fromNavDestination(null))

            val unmatchedDest: NavDestination = mockk()
            every { with(NavDestination.Companion) { unmatchedDest.hierarchy } } returns sequenceOf(unmatchedDest)
            every { with(NavDestination.Companion) { unmatchedDest.hasRoute<Any>(any()) } } returns false
            assertEquals(TopLevelDestination.START_DESTINATION, TopLevelDestination.fromNavDestination(unmatchedDest))
        } finally {
            unmockkObject(NavDestination.Companion)
        }
    }

    @Test
    fun `converts destination metadata to ModLabNavDestination`() {
        val navDestination = TopLevelDestination.MODULES.toNavDestination(label = "模块")

        assertEquals("modules", navDestination.id)
        assertEquals("模块", navDestination.label)
        assertSame(TopLevelDestination.MODULES.selectedIcon, navDestination.selectedIcon)
        assertSame(TopLevelDestination.MODULES.unselectedIcon, navDestination.unselectedIcon)
    }

    @Test
    fun `serializes and deserializes all type-safe destination routes`() {
        assertEquals(AppsDestination, Json.decodeFromString<AppsDestination>(Json.encodeToString(AppsDestination)))
        assertEquals(
            ModulesDestination,
            Json.decodeFromString<ModulesDestination>(Json.encodeToString(ModulesDestination)),
        )
        assertEquals(
            DiagnosticsDestination(),
            Json.decodeFromString<DiagnosticsDestination>(Json.encodeToString(DiagnosticsDestination())),
        )
        val filteredDiagnostics = DiagnosticsDestination(moduleFilter = "com.modlab.demo.xposed")
        assertEquals(
            filteredDiagnostics,
            Json.decodeFromString<DiagnosticsDestination>(Json.encodeToString(filteredDiagnostics)),
        )
        assertEquals(
            SettingsDestination,
            Json.decodeFromString<SettingsDestination>(Json.encodeToString(SettingsDestination)),
        )
    }
}
