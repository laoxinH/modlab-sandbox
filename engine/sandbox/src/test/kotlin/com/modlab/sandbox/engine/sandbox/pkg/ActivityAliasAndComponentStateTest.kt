package com.modlab.sandbox.engine.sandbox.pkg

import android.content.Intent
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapRequest
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestSlotProcessRouter
import com.modlab.sandbox.engine.sandbox.bootstrap.StaticReceiverRegistrar
import com.modlab.sandbox.engine.sandbox.process.IntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.StubIntentEnvelope
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.xmlpull.v1.XmlPullParser

class ActivityAliasAndComponentStateTest {
    @Test
    fun `activity-alias preserves own meta-data permission icon and label without inheriting target permission`() {
        val parsed = ManifestIntentFilterParser.parseManifestDetails(
            "com.example.app",
            fakeXmlPullParser(aliasMetadataEvents()),
        )
        assertEquals(2, parsed.activityAliases.size)
        val disabled = parsed.activityAliases.first { it.aliasName == "com.example.app.NumericDisabledAlias" }
        assertFalse(disabled.enabled)

        val target = VirtualComponentRecord(
            packageName = "com.example.app",
            className = "com.example.app.MainActivity",
            kind = VirtualComponentKind.ACTIVITY,
            permission = "com.example.INTERNAL_ONLY",
            icon = 0x7f080001,
            labelRes = 0x7f110001,
            metaData = listOf(VirtualMetaEntry("target.only", VirtualMetaEntry.TYPE_STRING, "secret")),
        )
        val merged = AndroidApkPackageParser.mergeManifestActivityAliases(listOf(target), parsed.activityAliases)
        val synthesized = merged.first { it.className == "com.example.app.PublicEntryAlias" }
        assertEquals("com.example.app.MainActivity", synthesized.targetActivity)
        assertEquals("com.example.ALIAS_PERM", synthesized.permission)
        assertEquals(0x7f080011, synthesized.icon)
        assertEquals(0x7f110022, synthesized.labelRes)
        assertEquals(
            listOf(
                VirtualMetaEntry("android.app.shortcuts", VirtualMetaEntry.TYPE_INT, 0x7f140001.toString()),
                VirtualMetaEntry("entry.mode", VirtualMetaEntry.TYPE_STRING, "splash"),
            ),
            synthesized.metaData,
        )
    }

    @Test
    fun `malformed activity-alias without name does not pollute targetActivity intent-filters`() {
        val events = listOf(
            XmlEvent(XmlPullParser.START_TAG, "manifest"),
            XmlEvent(XmlPullParser.START_TAG, "application"),
            XmlEvent(XmlPullParser.START_TAG, "activity", mapOf("name" to ".MainActivity")),
            XmlEvent(XmlPullParser.END_TAG, "activity"),
            XmlEvent(XmlPullParser.START_TAG, "activity-alias", mapOf("targetActivity" to ".MainActivity")),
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

        val parsed = ManifestIntentFilterParser.parseManifestDetails("com.example.bad", fakeXmlPullParser(events))
        assertTrue(parsed.activityAliases.isEmpty())
        assertNull(parsed.intentFiltersByClass["com.example.bad.MainActivity"])
    }

    @Test
    fun `service and provider info propagate enabled state and static receivers skip disabled entries`() {
        val store = VirtualPackageStore()
        val delegate = SandboxVirtualPackageDelegate(store, VirtualComponentResolver(store))
        val disabledService = VirtualComponentRecord(
            packageName = "com.example.state",
            className = "com.example.state.DisabledService",
            kind = VirtualComponentKind.SERVICE,
            enabled = false,
        )
        val disabledProvider = VirtualComponentRecord(
            packageName = "com.example.state",
            className = "com.example.state.DisabledProvider",
            kind = VirtualComponentKind.PROVIDER,
            authorities = listOf("com.example.state.disabled"),
            enabled = false,
        )
        val disabledReceiver = VirtualComponentRecord(
            packageName = "com.example.state",
            className = "com.example.state.DisabledReceiver",
            kind = VirtualComponentKind.RECEIVER,
            enabled = false,
            intentFilters = listOf(VirtualIntentFilter(actions = setOf("com.example.ACTION_PING"))),
        )
        val enabledReceiver = disabledReceiver.copy(
            className = "com.example.state.EnabledReceiver",
            enabled = true,
        )
        val pkg = VirtualPackageRecord(
            packageName = "com.example.state",
            label = "State",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "/sandbox/base.apk",
            nativeLibDir = "/sandbox/lib",
            components = listOf(disabledService, disabledProvider, disabledReceiver, enabledReceiver),
        )
        val appInfo = delegate.toApplicationInfo(pkg)

        assertFalse(delegate.toServiceInfo(disabledService, appInfo).enabled)
        assertFalse(delegate.toProviderInfo(disabledProvider, appInfo).enabled)
        val selectedReceivers = StaticReceiverRegistrar.selectProcessReceivers(
            components = pkg.components,
            packageName = pkg.packageName,
            resolvedProcessName = pkg.packageName,
        )
        assertEquals(listOf("com.example.state.EnabledReceiver"), selectedReceivers.map { it.className })
    }

    @Test
    fun `GuestSlotProcessRouter implicit activity routing skips disabled alias and picks enabled alias`() = runTest {
        val pkg = routerTestPackage()
        val store = VirtualPackageStore().apply { put(pkg) }
        var capturedTargetClass: String? = null
        val router = GuestSlotProcessRouter(
            request = GuestBootstrapRequest(
                slotIndex = 0,
                sandboxRoot = "/sandbox",
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10426,
                packageRecord = pkg,
            ),
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            intentRewriter = StubIntentRewriter("com.modlab.sandbox", capturingCarrier { capturedTargetClass = it }),
        )
        val implicitIntent = mockk<Intent>(relaxed = true) {
            every { component } returns null
            every { action } returns VirtualComponentResolver.ACTION_MAIN
            every { categories } returns setOf(VirtualComponentResolver.CATEGORY_LAUNCHER)
            every { `package` } returns "com.example.router"
            every { scheme } returns null
            every { type } returns null
            every { data } returns null
            every { flags } returns 0
        }

        val rewritten = router.createStartActivityDelegate().rewriteStartIntent("startActivity", implicitIntent)
        assertEquals(implicitIntent, rewritten)
        assertEquals("com.example.router.EnabledAlias", capturedTargetClass)
    }

    private fun aliasMetadataEvents(): List<XmlEvent> = listOf(
        XmlEvent(XmlPullParser.START_TAG, "manifest"),
        XmlEvent(XmlPullParser.START_TAG, "application"),
        XmlEvent(
            XmlPullParser.START_TAG,
            "activity-alias",
            mapOf(
                "name" to ".PublicEntryAlias",
                "targetActivity" to ".MainActivity",
                "permission" to "com.example.ALIAS_PERM",
                "icon" to "@0x7f080011",
                "label" to "@0x7f110022",
                "enabled" to "1",
            ),
        ),
        XmlEvent(XmlPullParser.START_TAG, "intent-filter"),
        XmlEvent(XmlPullParser.START_TAG, "action", mapOf("name" to "android.intent.action.MAIN")),
        XmlEvent(XmlPullParser.END_TAG, "action"),
        XmlEvent(XmlPullParser.START_TAG, "category", mapOf("name" to "android.intent.category.LAUNCHER")),
        XmlEvent(XmlPullParser.END_TAG, "category"),
        XmlEvent(XmlPullParser.END_TAG, "intent-filter"),
        XmlEvent(
            XmlPullParser.START_TAG,
            "meta-data",
            mapOf("name" to "android.app.shortcuts", "resource" to "@0x7f140001"),
        ),
        XmlEvent(XmlPullParser.END_TAG, "meta-data"),
        XmlEvent(XmlPullParser.START_TAG, "meta-data", mapOf("name" to "entry.mode", "value" to "splash")),
        XmlEvent(XmlPullParser.END_TAG, "meta-data"),
        XmlEvent(XmlPullParser.END_TAG, "activity-alias"),
        XmlEvent(
            XmlPullParser.START_TAG,
            "activity-alias",
            mapOf("name" to ".NumericDisabledAlias", "targetActivity" to ".MainActivity", "enabled" to "0"),
        ),
        XmlEvent(XmlPullParser.END_TAG, "activity-alias"),
        XmlEvent(XmlPullParser.END_TAG, "application"),
        XmlEvent(XmlPullParser.END_TAG, "manifest"),
        XmlEvent(XmlPullParser.END_DOCUMENT, null),
    )

    private fun routerTestPackage(): VirtualPackageRecord {
        val launcherFilter = listOf(
            VirtualIntentFilter(
                actions = setOf(VirtualComponentResolver.ACTION_MAIN),
                categories = setOf(VirtualComponentResolver.CATEGORY_LAUNCHER),
            ),
        )
        return VirtualPackageRecord(
            packageName = "com.example.router",
            label = "Router",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "/sandbox/base.apk",
            nativeLibDir = "/sandbox/lib",
            components = listOf(
                VirtualComponentRecord(
                    packageName = "com.example.router",
                    className = "com.example.router.DisabledAlias",
                    kind = VirtualComponentKind.ACTIVITY,
                    targetActivity = "com.example.router.MainActivity",
                    enabled = false,
                    intentFilters = launcherFilter,
                ),
                VirtualComponentRecord(
                    packageName = "com.example.router",
                    className = "com.example.router.EnabledAlias",
                    kind = VirtualComponentKind.ACTIVITY,
                    targetActivity = "com.example.router.MainActivity",
                    enabled = true,
                    intentFilters = launcherFilter,
                ),
            ),
        )
    }

    private fun capturingCarrier(onTarget: (String) -> Unit): IntentCarrierBridge = object : IntentCarrierBridge {
        override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent {
            onTarget(envelope.targetClassName)
            return targetIntent
        }

        override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? = null

        override fun readTargetComponent(intent: Intent): Pair<String, String>? = null

        override fun readAction(intent: Intent): String? = intent.action

        override fun readFlags(intent: Intent): Int = intent.flags
    }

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
