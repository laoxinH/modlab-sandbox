package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class SandboxIpcPayloadCodecTest {
    @Test
    fun encodeAndDecode_usesInlinePathAtOrBelowThreshold() {
        val transport = FakeSharedMemoryTransport()
        val codec = SandboxIpcPayloadCodec(transport = transport)
        val container = InMemoryPayloadContainer()
        val exactThresholdPayload = "a".repeat(SandboxIpcPayloadCodec.DEFAULT_INLINE_THRESHOLD_BYTES)

        val encoded = codec.encode(container, exactThresholdPayload, SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG)
        assertTrue(encoded is AppResult.Success)
        val encodedData = (encoded as AppResult.Success).data
        assertFalse(encodedData.usedSharedMemory)
        assertEquals(SandboxIpcPayloadCodec.DEFAULT_INLINE_THRESHOLD_BYTES, encodedData.byteSize)
        assertEquals(0, transport.allocatedHandles.size)
        assertNotNull(container.storedInlineJson)
        assertNull(container.storedSharedMemory)

        val decoded = codec.decode(container, SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG)
        assertTrue(decoded is AppResult.Success)
        val decodedData = (decoded as AppResult.Success).data
        assertFalse(decodedData.usedSharedMemory)
        assertEquals(exactThresholdPayload, decodedData.json)
    }

    @Test
    fun encodeAndDecode_handlesEmptyPayloadInline() {
        val transport = FakeSharedMemoryTransport()
        val codec = SandboxIpcPayloadCodec(transport = transport)
        val container = InMemoryPayloadContainer()

        val encoded = codec.encode(container, "", SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT)
        assertTrue(encoded is AppResult.Success)
        assertFalse((encoded as AppResult.Success).data.usedSharedMemory)

        val decoded = codec.decode(container, SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT)
        assertTrue(decoded is AppResult.Success)
        assertEquals("", (decoded as AppResult.Success).data.json)
    }

    @Test
    fun encodeAndDecode_roundTripsLarge1Point5MbAnd4MbUtf8PayloadsViaSharedMemory() {
        val transport = FakeSharedMemoryTransport()
        val codec = SandboxIpcPayloadCodec(transport = transport)

        val sizesMb = listOf(1_572_864, 4_194_304)
        sizesMb.forEach { approxBytes ->
            val container = InMemoryPayloadContainer()
            val unit = """{"pkg":"com.example.large","label":"测试大载荷😀"},"""
            val unitBytes = unit.toByteArray(Charsets.UTF_8).size
            val repeats = (approxBytes / unitBytes) + 1
            val largePayload = buildString(repeats * unit.length + 2) {
                append('[')
                repeat(repeats) { append(unit) }
                append(']')
            }
            val expectedByteLen = largePayload.toByteArray(Charsets.UTF_8).size
            assertTrue(expectedByteLen > SandboxIpcPayloadCodec.DEFAULT_INLINE_THRESHOLD_BYTES)

            val encoded = codec.encode(container, largePayload, SandboxIpcContract.METHOD_FETCH_VIRTUAL_PACKAGE)
            assertTrue(encoded is AppResult.Success)
            val encData = (encoded as AppResult.Success).data
            assertTrue(encData.usedSharedMemory)
            assertEquals(expectedByteLen, encData.byteSize)
            assertNull(container.storedInlineJson)
            val handle = container.storedSharedMemory as FakeSharedMemoryHandle
            assertFalse(handle.closed)

            val decoded = codec.decode(container, SandboxIpcContract.METHOD_FETCH_VIRTUAL_PACKAGE)
            assertTrue(decoded is AppResult.Success)
            val decData = (decoded as AppResult.Success).data
            assertTrue(decData.usedSharedMemory)
            assertEquals(expectedByteLen, decData.byteSize)
            assertEquals(largePayload, decData.json)
            assertTrue(handle.closed, "Client decode must close SharedMemoryHandle")
        }
    }

    @Test
    fun encode_usesUtf8ByteLengthRatherThanCharLength() {
        val transport = FakeSharedMemoryTransport()
        val codec = SandboxIpcPayloadCodec(transport = transport, inlineThresholdBytes = 10)
        val container = InMemoryPayloadContainer()
        // 4 CJK chars = 12 UTF-8 bytes (> 10 byte threshold even though length == 4)
        val payload = "中文载荷"

        val encoded = codec.encode(container, payload, SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG)
        assertTrue(encoded is AppResult.Success)
        assertTrue((encoded as AppResult.Success).data.usedSharedMemory)
        assertEquals(12, encoded.data.byteSize)

        val decoded = codec.decode(container, SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG)
        assertTrue(decoded is AppResult.Success)
        assertEquals(payload, (decoded as AppResult.Success).data.json)
    }

    @Test
    fun decode_returnsFailureWhenBothInlineAndSharedMemoryAreMissing() {
        val codec = SandboxIpcPayloadCodec(transport = FakeSharedMemoryTransport())
        val emptyContainer = InMemoryPayloadContainer()

        val result = codec.decode(emptyContainer, SandboxIpcContract.METHOD_RESOLVE_PROVIDER_AUTHORITY)
        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error as EngineError.Binder
        assertEquals(SandboxIpcPayloadCodec.CODE_MISSING_PAYLOAD, error.code)
        assertEquals(SandboxIpcContract.METHOD_RESOLVE_PROVIDER_AUTHORITY, error.methodName)
    }

    @Test
    fun encode_mapsTransportFailureToStructuredBinderError() {
        val failingTransport = object : SharedMemoryTransport {
            override fun write(bytes: ByteArray): SharedMemoryHandle = throw IOException("ashmem ENOMEM")
        }
        val codec = SandboxIpcPayloadCodec(transport = failingTransport, inlineThresholdBytes = 4)
        val container = InMemoryPayloadContainer()

        val result = codec.encode(container, "12345678", SandboxIpcContract.METHOD_FETCH_VIRTUAL_PACKAGE)
        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error as EngineError.Binder
        assertEquals(SandboxIpcPayloadCodec.CODE_SHMEM_WRITE_FAILED, error.code)
    }

    @Test
    fun decode_closesHandleEvenWhenDeclaredLengthIsInvalidOrReadThrows() {
        val codec = SandboxIpcPayloadCodec(transport = FakeSharedMemoryTransport())

        val invalidLengthHandle = FakeSharedMemoryHandle("hello".toByteArray(Charsets.UTF_8))
        val invalidLengthContainer = InMemoryPayloadContainer(
            storedSharedMemory = invalidLengthHandle,
            declaredLength = 9999,
        )
        val badLenResult = codec.decode(invalidLengthContainer, SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG)
        assertTrue(badLenResult is AppResult.Failure)
        assertEquals(
            SandboxIpcPayloadCodec.CODE_SHMEM_READ_FAILED,
            (badLenResult as AppResult.Failure).error.code,
        )
        assertTrue(invalidLengthHandle.closed, "Handle must be closed on invalid length")

        val throwingHandle = FakeSharedMemoryHandle("hello".toByteArray(Charsets.UTF_8), failOnRead = true)
        val throwingContainer = InMemoryPayloadContainer(
            storedSharedMemory = throwingHandle,
            declaredLength = 5,
        )
        val readErrResult = codec.decode(throwingContainer, SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG)
        assertTrue(readErrResult is AppResult.Failure)
        assertEquals(
            SandboxIpcPayloadCodec.CODE_SHMEM_READ_FAILED,
            (readErrResult as AppResult.Failure).error.code,
        )
        assertTrue(throwingHandle.closed, "Handle must be closed when readBytes throws")
    }

    @Test
    fun decode_fallsBackToRegionSizeWhenDeclaredLengthOmitted() {
        val codec = SandboxIpcPayloadCodec(transport = FakeSharedMemoryTransport())
        val raw = """{"ok":true}"""
        val handle = FakeSharedMemoryHandle(raw.toByteArray(Charsets.UTF_8))
        val container = InMemoryPayloadContainer(storedSharedMemory = handle, declaredLength = -1)

        val decoded = codec.decode(container, SandboxIpcContract.METHOD_FETCH_VIRTUAL_PACKAGE)
        assertTrue(decoded is AppResult.Success)
        assertEquals(raw, (decoded as AppResult.Success).data.json)
        assertTrue(handle.closed)
    }

    private class FakeSharedMemoryHandle(private val backing: ByteArray, private val failOnRead: Boolean = false) :
        SharedMemoryHandle {
        var closed: Boolean = false
            private set

        override val sizeBytes: Int
            get() = backing.size

        override fun readBytes(length: Int): ByteArray {
            if (failOnRead) throw IOException("simulated mmap failure")
            return backing.copyOf(length)
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeSharedMemoryTransport : SharedMemoryTransport {
        val allocatedHandles = mutableListOf<FakeSharedMemoryHandle>()

        override fun write(bytes: ByteArray): SharedMemoryHandle {
            val handle = FakeSharedMemoryHandle(bytes.copyOf())
            allocatedHandles += handle
            return handle
        }
    }

    private class InMemoryPayloadContainer(
        var storedInlineJson: String? = null,
        var storedSharedMemory: SharedMemoryHandle? = null,
        var declaredLength: Int = -1,
    ) : IpcPayloadTarget,
        IpcPayloadSource {
        override fun putInlineJson(json: String) {
            storedInlineJson = json
        }

        override fun putSharedMemory(handle: SharedMemoryHandle, byteLength: Int) {
            storedSharedMemory = handle
            declaredLength = byteLength
        }

        override fun getInlineJson(): String? = storedInlineJson

        override fun getSharedMemory(): SharedMemoryHandle? = storedSharedMemory

        override fun getDeclaredByteLength(): Int = declaredLength
    }
}
