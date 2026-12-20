package com.modlab.sandbox.engine.binder.loopback

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32

class DexBytecodeWriterTest {
    @Test
    fun `emits valid DEX 035 header, SHA-1, Adler32 checksum, and sorted string tables`() {
        val dex = DexBytecodeWriter.buildDex(buildSampleSpec())
        val buf = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)

        val magic = ByteArray(8).also { buf.get(it) }
        assertArrayEquals(byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00), magic)

        val recordedChecksum = buf.int
        val expectedChecksum = Adler32().apply { update(dex, 12, dex.size - 12) }.value.toInt()
        assertEquals(expectedChecksum, recordedChecksum)

        val recordedSha1 = ByteArray(20).also { buf.get(it) }
        val expectedSha1 = MessageDigest.getInstance("SHA-1").apply { update(dex, 32, dex.size - 32) }.digest()
        assertArrayEquals(expectedSha1, recordedSha1)

        assertEquals(dex.size, buf.int)
        assertEquals(0x70, buf.int)
        assertEquals(0x12345678, buf.int)

        buf.position(56)
        val stringCount = buf.int
        val stringIdsOff = buf.int
        assertTrue(stringCount > 10)
        val strings = (0 until stringCount).map { idx ->
            readMutf8String(dex, buf.getInt(stringIdsOff + idx * 4))
        }
        for (i in 1 until strings.size) {
            assertTrue(
                compareUnsignedUtf8(strings[i - 1], strings[i]) < 0,
                "string_ids must be strictly sorted: '${strings[i - 1]}' vs '${strings[i]}'",
            )
        }
        assertTrue("getInfo_enforcePermission" in strings)
        assertTrue("manyArgs" in strings)
        assertTrue("mBridge" in strings)
    }

    @Test
    fun `emits valid multi-class DEX 035 with neutral class descriptors`() {
        val spec1 = buildSampleSpec("Landroidx/os/internal/b/S1;")
        val spec2 = buildSampleSpec("Landroidx/os/internal/b/S2;")
        val dex = DexBytecodeWriter.buildMultiClassDex(listOf(spec1, spec2))
        val buf = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)

        val expectedChecksum = Adler32().apply { update(dex, 12, dex.size - 12) }.value.toInt()
        assertEquals(expectedChecksum, buf.getInt(8))
        assertEquals(2, buf.getInt(96), "class_defs_size should equal 2")
        assertTrue("modlab" !in spec1.classDescriptor.lowercase())
        assertTrue("sandbox" !in spec1.classDescriptor.lowercase())
        assertTrue("loopback" !in spec1.classDescriptor.lowercase())
    }

    private fun buildSampleSpec(classDescriptor: String = "Landroidx/os/internal/b/S1;"): StubClassSpec = StubClassSpec(
        classDescriptor = classDescriptor,
        superDescriptor = "Landroid/content/pm/IPackageManager\$Stub;",
        superInitParamDescriptor = "Landroid/os/PermissionEnforcer;",
        methods = listOf(
            StubMethodSpec("ping", emptyList(), "V"),
            StubMethodSpec("check", listOf("Ljava/lang/String;", "I", "J", "Z"), "Z"),
            StubMethodSpec("getUid", listOf("Ljava/lang/String;", "D", "F", "B", "S", "C"), "J"),
            StubMethodSpec(
                "manyArgs",
                listOf(
                    "Ljava/lang/String;",
                    "I",
                    "J",
                    "Ljava/lang/String;",
                    "I",
                    "J",
                    "Z",
                    "F",
                    "D",
                    "[Ljava/lang/String;",
                    "I",
                    "J",
                    "Ljava/lang/Object;",
                    "I",
                    "Ljava/lang/String;",
                    "Z",
                ),
                "Ljava/lang/String;",
            ),
        ),
        enforcePermissionMethods = listOf("getInfo_enforcePermission"),
    )

    private fun readMutf8String(dex: ByteArray, start: Int): String {
        var cursor = start
        // Skip ULEB128 utf16_size
        while ((dex[cursor].toInt() and 0x80) != 0) {
            cursor++
        }
        cursor++
        var end = cursor
        while (dex[end].toInt() != 0) {
            end++
        }
        return String(dex, cursor, end - cursor, Charsets.UTF_8)
    }

    private fun compareUnsignedUtf8(a: String, b: String): Int {
        val ba = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        val limit = minOf(ba.size, bb.size)
        for (i in 0 until limit) {
            val cmp = (ba[i].toInt() and 0xFF) - (bb[i].toInt() and 0xFF)
            if (cmp != 0) return cmp
        }
        return ba.size - bb.size
    }
}
