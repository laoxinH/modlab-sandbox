package com.modlab.sandbox.engine.sandbox.process

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StubProviderUriCodecTest {
    private val stubAuthoritySlot1 = StubComponentNames.stubProviderAuthority("com.modlab.sandbox", 1)

    @Test
    fun `roundtrips multiple distinct guest authorities hosted on the same stub slot without collisions`() {
        val uriA = "content://com.example.app.authA/items/42?filter=active&sort=desc#top"
        val uriB = "content://com.example.app.authB/settings"
        val uriRoot = "content://com.example.app.authC"

        val encodedA = StubProviderUriCodec.encodeGuestUriString(stubAuthoritySlot1, uriA)
        val encodedB = StubProviderUriCodec.encodeGuestUriString(stubAuthoritySlot1, uriB)
        val encodedRoot = StubProviderUriCodec.encodeGuestUriString(stubAuthoritySlot1, uriRoot)

        assertEquals(
            "content://$stubAuthoritySlot1/com.example.app.authA/items/42?filter=active&sort=desc#top",
            encodedA,
        )
        assertEquals("content://$stubAuthoritySlot1/com.example.app.authB/settings", encodedB)
        assertEquals("content://$stubAuthoritySlot1/com.example.app.authC", encodedRoot)

        val decodedA = StubProviderUriCodec.decodeStubUriString(encodedA)
        val decodedB = StubProviderUriCodec.decodeStubUriString(encodedB)
        val decodedRoot = StubProviderUriCodec.decodeStubUriString(encodedRoot)

        assertNotNull(decodedA)
        assertEquals("com.example.app.authA", decodedA!!.guestAuthority)
        assertEquals(uriA, decodedA.guestUriString)
        assertEquals(1, decodedA.stubSlotIndex)

        assertNotNull(decodedB)
        assertEquals("com.example.app.authB", decodedB!!.guestAuthority)
        assertEquals(uriB, decodedB.guestUriString)

        assertNotNull(decodedRoot)
        assertEquals("com.example.app.authC", decodedRoot!!.guestAuthority)
        assertEquals(uriRoot, decodedRoot.guestUriString)
    }

    @Test
    fun `handles special characters in authority and prevents double encoding`() {
        val specialGuestUri = "content://0@com.example.special:auth%20x/path/to/file?q=a%20b"
        val encodedOnce = StubProviderUriCodec.encodeGuestUriString(stubAuthoritySlot1, specialGuestUri)
        val encodedTwice = StubProviderUriCodec.encodeGuestUriString(stubAuthoritySlot1, encodedOnce)

        assertEquals(encodedOnce, encodedTwice)
        val decoded = StubProviderUriCodec.decodeStubUriString(encodedOnce)
        assertNotNull(decoded)
        assertEquals("0@com.example.special:auth%20x", decoded!!.guestAuthority)
        assertEquals(specialGuestUri, decoded.guestUriString)
    }

    @Test
    fun `leaves non-content and non-stub URIs untouched`() {
        val fileUri = "file:///data/user/0/com.example/cache/a.png"
        assertEquals(fileUri, StubProviderUriCodec.encodeGuestUriString(stubAuthoritySlot1, fileUri))
        assertNull(StubProviderUriCodec.decodeStubUriString(fileUri))
        assertNull(StubProviderUriCodec.decodeStubUriString("content://com.android.contacts/data"))
        assertEquals(
            "content://com.android.contacts/data",
            StubProviderUriCodec.unwrapStubUriStringOrSelf("content://com.android.contacts/data"),
        )
    }

    @Test
    fun `packs and unpacks call target authority without mutating caller extras`() {
        val original = linkedMapOf<String, Any?>("userKey" to "userVal", "count" to 7)
        val packed = StubProviderUriCodec.packCallAuthorityMap(original, "com.modlab.sample.guest.remoteprobe")

        assertFalse(original.containsKey(StubProviderUriCodec.EXTRA_CP_TARGET_AUTHORITY))
        assertEquals("com.modlab.sample.guest.remoteprobe", packed[StubProviderUriCodec.EXTRA_CP_TARGET_AUTHORITY])
        assertEquals("userVal", packed["userKey"])

        val (unpackedAuth, cleaned) = StubProviderUriCodec.unpackCallAuthorityMap(packed)
        assertEquals("com.modlab.sample.guest.remoteprobe", unpackedAuth)
        assertNotNull(cleaned)
        assertFalse(cleaned!!.containsKey(StubProviderUriCodec.EXTRA_CP_TARGET_AUTHORITY))
        assertEquals("userVal", cleaned["userKey"])
        assertEquals(7, cleaned["count"])
    }
}
