package com.modlab.sandbox.engine.sandbox.pkg

import android.content.res.Resources
import android.content.res.XmlResourceParser
import com.modlab.sandbox.core.error.AppResult
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.xmlpull.v1.XmlPullParser

class ManifestIntentFilterParserTest {
    @Test
    fun `activity alias launcher filter attaches to targetActivity and beats earlier activity`() {
        val parsed = ManifestIntentFilterParser.parseManifestXml(
            "org.telegram.messenger",
            fakeXmlPullParser(telegramAliasEvents()),
        )
        val launchFilters = parsed["org.telegram.ui.LaunchActivity"].orEmpty()
        assertEquals(1, launchFilters.size)
        assertTrue("android.intent.action.MAIN" in launchFilters.first().actions)
        assertTrue("android.intent.category.LAUNCHER" in launchFilters.first().categories)

        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        kotlinx.coroutines.runBlocking {
            store.put(telegramPackageRecord(launchFilters))
        }

        val resolved = resolver.resolveLauncherActivity("org.telegram.messenger")
        assertTrue(resolved is AppResult.Success)
        assertEquals("org.telegram.ui.LaunchActivity", (resolved as AppResult.Success).data.className)
    }

    @Test
    fun `parseManifestDetails preserves activity-alias identity separately from targetActivity`() {
        val parsed = ManifestIntentFilterParser.parseManifestDetails(
            "com.example.reader",
            fakeXmlPullParser(splashAliasMergedMainEvents()),
        )

        val mainFilters = parsed.intentFiltersByClass["com.example.reader.MainFragmentActivity"].orEmpty()
        val aliasFilters = parsed.intentFiltersByClass["com.example.reader.SplashActivity"].orEmpty()
        assertEquals(1, mainFilters.size)
        assertTrue("android.intent.action.VIEW" in mainFilters.first().actions)
        assertFalse("android.intent.action.MAIN" in mainFilters.first().actions)

        assertEquals(1, aliasFilters.size)
        assertTrue("android.intent.action.MAIN" in aliasFilters.first().actions)
        assertTrue("android.intent.category.LAUNCHER" in aliasFilters.first().categories)

        assertEquals(2, parsed.activityAliases.size)
        val enabledAlias = parsed.activityAliases.first { it.aliasName == "com.example.reader.SplashActivity" }
        assertEquals("com.example.reader.MainFragmentActivity", enabledAlias.targetActivity)
        assertTrue(enabledAlias.enabled)
        assertEquals(true, enabledAlias.exported)
        val disabledAlias = parsed.activityAliases.first { it.aliasName == "com.example.reader.DisabledAltIcon" }
        assertFalse(disabledAlias.enabled)
    }

    @Test
    fun `mergeManifestActivityAliases synthesizes enabled alias and preserves alias launcher resolution`() {
        val parsed = ManifestIntentFilterParser.parseManifestDetails(
            "com.example.reader",
            fakeXmlPullParser(splashAliasMergedMainEvents()),
        )
        val rawActivities = listOf(sampleReaderMainActivity(parsed))

        val merged = AndroidApkPackageParser.mergeManifestActivityAliases(rawActivities, parsed.activityAliases)
        assertEquals(2, merged.size)
        val aliasRecord = merged.first { it.className == "com.example.reader.SplashActivity" }
        assertEquals("com.example.reader.MainFragmentActivity", aliasRecord.targetActivity)
        assertEquals(0x7f0900eb, aliasRecord.theme)
        assertEquals(3, aliasRecord.screenOrientation)
        assertEquals(1, aliasRecord.launchMode)
        assertTrue(aliasRecord.enabled)
        assertTrue(merged.none { it.className == "com.example.reader.DisabledAltIcon" })

        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val pkg = readerPackageRecord(merged)
        kotlinx.coroutines.runBlocking { store.put(pkg) }

        val resolved = resolver.resolveLauncherActivity("com.example.reader")
        assertTrue(resolved is AppResult.Success)
        val launcher = (resolved as AppResult.Success).data
        assertEquals("com.example.reader.SplashActivity", launcher.className)
        assertEquals("com.example.reader.MainFragmentActivity", launcher.targetActivity)

        val delegate = SandboxVirtualPackageDelegate(store, resolver)
        val activityInfo = delegate.toActivityInfo(launcher, delegate.toApplicationInfo(pkg))
        assertEquals("com.example.reader.SplashActivity", activityInfo.name)
        assertEquals("com.example.reader.MainFragmentActivity", activityInfo.targetActivity)
        assertTrue(activityInfo.enabled)
    }

    private fun sampleReaderMainActivity(parsed: ParsedManifestIntentData): VirtualComponentRecord =
        VirtualComponentRecord(
            packageName = "com.example.reader",
            className = "com.example.reader.MainFragmentActivity",
            kind = VirtualComponentKind.ACTIVITY,
            processName = "com.example.reader",
            exported = true,
            intentFilters = parsed.intentFiltersByClass["com.example.reader.MainFragmentActivity"].orEmpty(),
            theme = 0x7f0900eb,
            launchMode = 1,
            screenOrientation = 3,
            isTranslucent = false,
        )

    private fun readerPackageRecord(components: List<VirtualComponentRecord>): VirtualPackageRecord =
        VirtualPackageRecord(
            packageName = "com.example.reader",
            label = "Reader",
            versionName = "1.0.0",
            versionCode = 1L,
            baseApkPath = "/sandbox/base.apk",
            nativeLibDir = "/sandbox/lib",
            components = components,
        )

    @Test
    fun `mergeManifestActivityAliases enriches existing alias from PackageInfo and ignores dangling target`() {
        val target = VirtualComponentRecord(
            packageName = "com.example.reader",
            className = "com.example.reader.MainActivity",
            kind = VirtualComponentKind.ACTIVITY,
            theme = 0x7f010001,
            screenOrientation = 1,
            isTranslucent = true,
        )
        val existingAlias = VirtualComponentRecord(
            packageName = "com.example.reader",
            className = "com.example.reader.EntryAlias",
            kind = VirtualComponentKind.ACTIVITY,
            theme = 0,
            screenOrientation = VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
            targetActivity = null,
        )
        val launcherFilter = VirtualIntentFilter(
            actions = setOf(VirtualComponentResolver.ACTION_MAIN),
            categories = setOf(VirtualComponentResolver.CATEGORY_LAUNCHER),
        )
        val aliases = listOf(
            ParsedActivityAlias(
                aliasName = "com.example.reader.EntryAlias",
                targetActivity = "com.example.reader.MainActivity",
                enabled = true,
                intentFilters = listOf(launcherFilter),
            ),
            ParsedActivityAlias(
                aliasName = "com.example.reader.DanglingAlias",
                targetActivity = "com.example.reader.MissingActivity",
                enabled = true,
                intentFilters = listOf(launcherFilter),
            ),
        )

        val merged = AndroidApkPackageParser.mergeManifestActivityAliases(listOf(target, existingAlias), aliases)
        assertEquals(2, merged.size)
        val enriched = merged.first { it.className == "com.example.reader.EntryAlias" }
        assertEquals("com.example.reader.MainActivity", enriched.targetActivity)
        assertEquals(0x7f010001, enriched.theme)
        assertEquals(1, enriched.screenOrientation)
        assertTrue(enriched.isTranslucent)
        assertEquals(listOf(launcherFilter), enriched.intentFilters)
        assertNull(merged.firstOrNull { it.className == "com.example.reader.DanglingAlias" })
    }

    @Test
    fun `parseManifestDetails resolves boolean resource references on activity-alias enabled attribute`() {
        val events = listOf(
            XmlEvent(XmlPullParser.START_TAG, "manifest"),
            XmlEvent(XmlPullParser.START_TAG, "application"),
            XmlEvent(
                XmlPullParser.START_TAG,
                "activity-alias",
                mapOf(
                    "name" to ".ResControlledAlias",
                    "targetActivity" to ".MainActivity",
                    "enabled" to "@2131034112",
                ),
            ),
            XmlEvent(XmlPullParser.END_TAG, "activity-alias"),
            XmlEvent(XmlPullParser.END_TAG, "application"),
            XmlEvent(XmlPullParser.END_TAG, "manifest"),
            XmlEvent(XmlPullParser.END_DOCUMENT, null),
        )
        val resources = mockk<Resources>()
        every { resources.getBoolean(2131034112) } returns false
        val parser = fakeAttrXmlPullParser(events, mapOf("enabled" to 2131034112))

        val parsed = ManifestIntentFilterParser.parseManifestDetails("com.example.res", parser, resources)
        assertEquals(1, parsed.activityAliases.size)
        assertFalse(parsed.activityAliases.single().enabled)
    }

    private fun splashAliasMergedMainEvents(): List<XmlEvent> = listOf(
        XmlEvent(XmlPullParser.START_TAG, "manifest"),
        XmlEvent(XmlPullParser.START_TAG, "application"),
        XmlEvent(XmlPullParser.START_TAG, "activity", mapOf("name" to ".MainFragmentActivity")),
        XmlEvent(XmlPullParser.START_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.START_TAG, "action", mapOf("name" to "android.intent.action.VIEW")),
        XmlEvent(XmlPullParser.END_TAG, "action"),
        XmlEvent(XmlPullParser.START_TAG, "category", mapOf("name" to "android.intent.category.DEFAULT")),
        XmlEvent(XmlPullParser.END_TAG, "category"),
        XmlEvent(XmlPullParser.END_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.END_TAG, "activity"),
        XmlEvent(
            XmlPullParser.START_TAG,
            "activity-alias",
            mapOf(
                "name" to ".SplashActivity",
                "exported" to "true",
                "targetActivity" to ".MainFragmentActivity",
            ),
        ),
        XmlEvent(XmlPullParser.START_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.START_TAG, "action", mapOf("name" to "android.intent.action.MAIN")),
        XmlEvent(XmlPullParser.END_TAG, "action"),
        XmlEvent(XmlPullParser.START_TAG, "category", mapOf("name" to "android.intent.category.LAUNCHER")),
        XmlEvent(XmlPullParser.END_TAG, "category"),
        XmlEvent(XmlPullParser.END_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.END_TAG, "activity-alias"),
        XmlEvent(
            XmlPullParser.START_TAG,
            "activity-alias",
            mapOf(
                "name" to ".DisabledAltIcon",
                "enabled" to "false",
                "targetActivity" to ".MainFragmentActivity",
            ),
        ),
        XmlEvent(XmlPullParser.START_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.START_TAG, "action", mapOf("name" to "android.intent.action.MAIN")),
        XmlEvent(XmlPullParser.END_TAG, "action"),
        XmlEvent(XmlPullParser.START_TAG, "category", mapOf("name" to "android.intent.category.LAUNCHER")),
        XmlEvent(XmlPullParser.END_TAG, "category"),
        XmlEvent(XmlPullParser.END_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.END_TAG, "activity-alias"),
        XmlEvent(XmlPullParser.END_TAG, "application"),
        XmlEvent(XmlPullParser.END_TAG, "manifest"),
        XmlEvent(XmlPullParser.END_DOCUMENT, null),
    )

    private fun fakeAttrXmlPullParser(events: List<XmlEvent>, resourceIds: Map<String, Int>): XmlPullParser {
        var idx = 0
        val parser = mockk<XmlResourceParser>(relaxed = true)
        every { parser.eventType } answers { events[idx].type }
        every { parser.name } answers { events[idx].tagName }
        every { parser.getAttributeValue(any(), any()) } answers {
            val attrName = secondArg<String>().removePrefix("android:")
            events[idx].attrs[attrName]
        }
        every { parser.getAttributeResourceValue(any(), any(), any()) } answers {
            val attrName = secondArg<String>().removePrefix("android:")
            resourceIds[attrName] ?: thirdArg()
        }
        every { parser.next() } answers {
            if (idx < events.lastIndex) idx++
            events[idx].type
        }
        return parser
    }

    private fun telegramAliasEvents(): List<XmlEvent> = listOf(
        XmlEvent(XmlPullParser.START_TAG, "manifest"),
        XmlEvent(XmlPullParser.START_TAG, "application"),
        XmlEvent(XmlPullParser.START_TAG, "activity", mapOf("name" to ".GoogleVoiceClientActivity")),
        XmlEvent(XmlPullParser.END_TAG, "activity"),
        XmlEvent(XmlPullParser.START_TAG, "activity", mapOf("name" to "org.telegram.ui.LaunchActivity")),
        XmlEvent(XmlPullParser.END_TAG, "activity"),
        XmlEvent(
            XmlPullParser.START_TAG,
            "activity-alias",
            mapOf("name" to ".DefaultIcon", "targetActivity" to "org.telegram.ui.LaunchActivity"),
        ),
        XmlEvent(XmlPullParser.START_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.START_TAG, "action", mapOf("name" to "android.intent.action.MAIN")),
        XmlEvent(XmlPullParser.END_TAG, "action"),
        XmlEvent(XmlPullParser.START_TAG, "category", mapOf("name" to "android.intent.category.LAUNCHER")),
        XmlEvent(XmlPullParser.END_TAG, "category"),
        XmlEvent(XmlPullParser.END_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.END_TAG, "activity-alias"),
        XmlEvent(XmlPullParser.END_TAG, "application"),
        XmlEvent(XmlPullParser.END_TAG, "manifest"),
        XmlEvent(XmlPullParser.END_DOCUMENT, null),
    )

    private fun telegramPackageRecord(launchFilters: List<VirtualIntentFilter>): VirtualPackageRecord =
        VirtualPackageRecord(
            packageName = "org.telegram.messenger",
            label = "Telegram",
            versionName = "13.4.6",
            versionCode = 1L,
            baseApkPath = "/sandbox/base.apk",
            nativeLibDir = "/sandbox/lib",
            components = listOf(
                VirtualComponentRecord(
                    packageName = "org.telegram.messenger",
                    className = "org.telegram.messenger.GoogleVoiceClientActivity",
                    kind = VirtualComponentKind.ACTIVITY,
                    exported = true,
                ),
                VirtualComponentRecord(
                    packageName = "org.telegram.messenger",
                    className = "org.telegram.ui.LaunchActivity",
                    kind = VirtualComponentKind.ACTIVITY,
                    exported = true,
                    intentFilters = launchFilters,
                ),
            ),
        )

    private data class XmlEvent(val type: Int, val tagName: String?, val attrs: Map<String, String> = emptyMap())

    private fun fakeXmlPullParser(events: List<XmlEvent>): XmlPullParser {
        var idx = 0
        val parser = mockk<XmlPullParser>(relaxed = true)
        every { parser.eventType } answers { events[idx].type }
        every { parser.name } answers { events[idx].tagName }
        every { parser.getAttributeValue(any(), any()) } answers {
            val attrName = secondArg<String>().removePrefix("android:")
            events[idx].attrs[attrName]
        }
        every { parser.next() } answers {
            if (idx < events.lastIndex) idx++
            events[idx].type
        }
        return parser
    }
}
