package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.error.AppResult
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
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
