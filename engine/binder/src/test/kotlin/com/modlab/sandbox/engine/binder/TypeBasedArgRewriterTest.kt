package com.modlab.sandbox.engine.binder

import android.content.AttributionSource
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TypeBasedArgRewriterTest {
    private val context = BinderContext(
        hostPackageName = HOST_PKG,
        guestPackageName = GUEST_PKG,
        userId = 0,
        hostUid = HOST_UID,
        authorityMappings = mapOf(GUEST_AUTH to HOST_STUB_AUTH),
    )

    private val testFactory = FakeAndroidArgFactory()
    private val engine = ArgRewriterEngine(testFactory)

    @Test
    fun `rewritePackageNameArgs replaces guest package regardless of parameter index`() {
        val args = arrayOf<Any?>(1001, GUEST_PKG, null, true, GUEST_PKG)
        val count = TypeBasedArgRewriter.rewritePackageNameArgs(
            args = args,
            guestPackage = GUEST_PKG,
            hostPackage = HOST_PKG,
        )

        assertEquals(2, count)
        assertArrayEquals(
            arrayOf<Any?>(1001, HOST_PKG, null, true, HOST_PKG),
            args,
        )
    }

    @Test
    fun `rewritePackageNameArgs rewrites guest entries inside String arrays while keeping other packages`() {
        val packages = arrayOf(OTHER_PKG, GUEST_PKG, HOST_PKG)
        val args = arrayOf<Any?>(42, packages, OTHER_PKG)

        val count = TypeBasedArgRewriter.rewritePackageNameArgs(args, GUEST_PKG, HOST_PKG)

        assertEquals(1, count)
        assertArrayEquals(arrayOf(OTHER_PKG, HOST_PKG, HOST_PKG), packages)
        assertEquals(OTHER_PKG, args[2])
    }

    @Test
    fun `rewriteComponentNameArgs rewrites guest ComponentName at arbitrary positions`() {
        val guestComp = mockComponent(GUEST_PKG, "com.example.guest.MainActivity")
        val systemComp = mockComponent(OTHER_PKG, "com.other.Service")
        val args = arrayOf<Any?>(systemComp, 7, guestComp, "ignored")

        val count = engine.rewriteComponentNameArgs(args, GUEST_PKG, HOST_PKG)

        assertEquals(1, count)
        assertSame(systemComp, args[0])
        val rewritten = args[2] as ComponentName
        assertEquals(HOST_PKG, rewritten.packageName)
        assertEquals("com.example.guest.MainActivity", rewritten.className)
    }

    @Test
    fun `rewriteIntentArgs rewrites package component data uri and nested selector intent`() {
        val guestComp = mockComponent(GUEST_PKG, "com.example.guest.TargetActivity")
        val guestUri = mockUri(GUEST_AUTH)
        val selector = mockIntent(pkg = GUEST_PKG, comp = null, data = null, selector = null)
        val mainIntent = mockIntent(pkg = GUEST_PKG, comp = guestComp, data = guestUri, selector = selector)
        val args = arrayOf<Any?>("prefix", 99, mainIntent)

        val count = engine.rewriteIntentArgs(args, context)

        val compSlot = slot<ComponentName>()
        val uriSlot = slot<Uri>()
        assertEquals(1, count)
        verify { mainIntent.setPackage(HOST_PKG) }
        verify { mainIntent.component = capture(compSlot) }
        verify { mainIntent.setData(capture(uriSlot)) }
        verify { selector.setPackage(HOST_PKG) }
        assertEquals(HOST_PKG, compSlot.captured.packageName)
        assertEquals("com.example.guest.TargetActivity", compSlot.captured.className)
        assertEquals(HOST_STUB_AUTH, uriSlot.captured.authority)
    }

    @Test
    fun `rewriteAttributionSourceArgs recursively fixes nested Android 15 AttributionSource chain`() {
        val leafGuest = mockAttribution(pkg = GUEST_PKG, uid = GUEST_UID, tag = "leaf", next = null)
        val middleHostWrongUid = mockAttribution(pkg = HOST_PKG, uid = GUEST_UID, tag = "mid", next = leafGuest)
        val rootSystem = mockAttribution(pkg = OTHER_PKG, uid = 1000, tag = "root", next = middleHostWrongUid)
        val args = arrayOf<Any?>(true, rootSystem, 123)

        val count = engine.rewriteAttributionSourceArgs(args, context)

        assertEquals(1, count)
        val rewrittenRoot = args[1] as AttributionSource
        assertNotSame(rootSystem, rewrittenRoot)
        assertEquals(OTHER_PKG, rewrittenRoot.packageName)
        assertEquals(1000, rewrittenRoot.uid)

        val rewrittenMid = rewrittenRoot.next!!
        assertEquals(HOST_PKG, rewrittenMid.packageName)
        assertEquals(HOST_UID, rewrittenMid.uid)
        assertEquals("mid", rewrittenMid.attributionTag)

        val rewrittenLeaf = rewrittenMid.next!!
        assertEquals(HOST_PKG, rewrittenLeaf.packageName)
        assertEquals(HOST_UID, rewrittenLeaf.uid)
        assertEquals("leaf", rewrittenLeaf.attributionTag)
    }

    @Test
    fun `rewriteAttributionSourceArgs keeps unrelated chain untouched by identity`() {
        val unrelated = mockAttribution(pkg = OTHER_PKG, uid = 1000, tag = "sys", next = null)
        val args = arrayOf<Any?>(unrelated)

        val count = engine.rewriteAttributionSourceArgs(args, context)

        assertEquals(0, count)
        assertSame(unrelated, args[0])
    }

    @Test
    fun `rewriteUriArgs maps configured authorities in single Uri and Uri arrays`() {
        val mapped = mockUri(GUEST_AUTH)
        val unmapped = mockUri("settings")
        val uriArray = arrayOf(mapped, unmapped)
        val args = arrayOf<Any?>(mapped, uriArray, unmapped)

        val count = engine.rewriteUriArgs(args, context.authorityMappings)

        assertEquals(2, count)
        assertEquals(HOST_STUB_AUTH, (args[0] as Uri).authority)
        assertEquals(HOST_STUB_AUTH, uriArray[0].authority)
        assertSame(unmapped, uriArray[1])
        assertSame(unmapped, args[2])
    }

    @Test
    fun `rewriteAll produces identical rewrites across shifted Android 15 16 17 argument orders`() {
        val attrA = mockAttribution(pkg = GUEST_PKG, uid = GUEST_UID, tag = "a", next = null)
        val compA = mockComponent(GUEST_PKG, "com.example.guest.A")
        val intentA = mockIntent(pkg = GUEST_PKG, comp = null, data = null, selector = null)
        val uriA = mockUri(GUEST_AUTH)
        val layoutApi35 = arrayOf<Any?>(attrA, 0, GUEST_PKG, uriA, compA, intentA)

        val attrB = mockAttribution(pkg = GUEST_PKG, uid = GUEST_UID, tag = "b", next = null)
        val compB = mockComponent(GUEST_PKG, "com.example.guest.B")
        val intentB = mockIntent(pkg = GUEST_PKG, comp = null, data = null, selector = null)
        val uriB = mockUri(GUEST_AUTH)
        val layoutApi37 = arrayOf<Any?>(intentB, compB, true, uriB, GUEST_PKG, attrB, 777)

        val stats35 = engine.rewriteAll(layoutApi35, context)
        val stats37 = engine.rewriteAll(layoutApi37, context)

        assertEquals(RewriteStats(1, 1, 1, 1, 1), stats35)
        assertEquals(stats35, stats37)
        assertEquals(HOST_PKG, layoutApi35[2])
        assertEquals(HOST_PKG, layoutApi37[4])
        assertEquals(HOST_PKG, (layoutApi35[0] as AttributionSource).packageName)
        assertEquals(HOST_PKG, (layoutApi37[5] as AttributionSource).packageName)
    }

    @Test
    fun `rewriteAll respects RewriteOptions selectivity`() {
        val attr = mockAttribution(pkg = GUEST_PKG, uid = GUEST_UID, tag = "t", next = null)
        val comp = mockComponent(GUEST_PKG, "com.example.guest.C")
        val uri = mockUri(GUEST_AUTH)
        val args = arrayOf<Any?>(GUEST_PKG, attr, comp, uri)

        val stats = engine.rewriteAll(args, context, RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)

        assertEquals(RewriteStats(packageNames = 1, attributionSources = 1), stats)
        assertEquals(HOST_PKG, args[0])
        assertSame(comp, args[2])
        assertSame(uri, args[3])
    }

    @Test
    fun `DefaultAndroidArgFactory skips deviceId copy on API 34 and applies it on API 35`() {
        val builder = mockk<AttributionSource.Builder>(relaxed = true)
        val source = mockAttribution(pkg = GUEST_PKG, uid = GUEST_UID, tag = "t", next = null)
        var copyCount = 0

        val appliedOn34 = DefaultAndroidArgFactory.applyDeviceIdIfSupported(
            builder = builder,
            source = source,
            sdkInt = 34,
        ) { _, _ -> copyCount++ }
        val appliedOn35 = DefaultAndroidArgFactory.applyDeviceIdIfSupported(
            builder = builder,
            source = source,
            sdkInt = 35,
        ) { _, _ -> copyCount++ }

        assertFalse(appliedOn34)
        assertTrue(appliedOn35)
        assertEquals(1, copyCount)
    }

    private fun mockComponent(pkg: String, cls: String): ComponentName = mockk {
        every { packageName } returns pkg
        every { className } returns cls
    }

    private fun mockUri(auth: String): Uri = mockk {
        every { authority } returns auth
    }

    private fun mockIntent(pkg: String?, comp: ComponentName?, data: Uri?, selector: Intent?): Intent =
        mockk(relaxed = true) {
            every { `package` } returns pkg
            every { component } returns comp
            every { getData() } returns data
            every { getSelector() } returns selector
        }

    private fun mockAttribution(pkg: String?, uid: Int, tag: String?, next: AttributionSource?): AttributionSource =
        mockk {
            every { packageName } returns pkg
            every { getUid() } returns uid
            every { pid } returns 4321
            every { attributionTag } returns tag
            every { deviceId } returns 0
            every { getNext() } returns next
        }

    private inner class FakeAndroidArgFactory : AndroidArgFactory {
        override fun createComponentName(packageName: String, className: String): ComponentName =
            mockComponent(packageName, className)

        override fun rebuildAttributionSource(
            source: AttributionSource,
            newPackageName: String?,
            newUid: Int,
            newNext: AttributionSource?,
        ): AttributionSource = mockAttribution(
            pkg = newPackageName,
            uid = newUid,
            tag = source.attributionTag,
            next = newNext,
        )

        override fun replaceUriAuthority(uri: Uri, newAuthority: String): Uri = mockUri(newAuthority)
    }

    companion object {
        private const val HOST_PKG = "com.modlab.sandbox"
        private const val GUEST_PKG = "com.example.guest"
        private const val OTHER_PKG = "com.android.systemui"
        private const val HOST_UID = 10200
        private const val GUEST_UID = 10999
        private const val GUEST_AUTH = "com.example.guest.provider"
        private const val HOST_STUB_AUTH = "com.modlab.sandbox.stub.p0"
    }
}
