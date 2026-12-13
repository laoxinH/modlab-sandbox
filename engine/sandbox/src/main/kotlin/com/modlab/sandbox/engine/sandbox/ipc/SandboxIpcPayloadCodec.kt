package com.modlab.sandbox.engine.sandbox.ipc

import android.os.Bundle
import android.os.SharedMemory
import android.system.OsConstants
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import java.nio.ByteBuffer

/**
 * Readable handle over a shared-memory IPC region, abstracted for pure JVM unit testing.
 */
interface SharedMemoryHandle : AutoCloseable {
    val sizeBytes: Int

    fun readBytes(length: Int): ByteArray
}

/**
 * Allocates and seals read-only shared-memory regions for oversized IPC payloads.
 */
interface SharedMemoryTransport {
    fun write(bytes: ByteArray): SharedMemoryHandle
}

/**
 * Abstraction over a writable IPC container ([Bundle] in production, in-memory map in JVM tests).
 */
interface IpcPayloadTarget {
    fun putInlineJson(json: String)

    fun putSharedMemory(handle: SharedMemoryHandle, byteLength: Int)
}

/**
 * Abstraction over a readable IPC container ([Bundle] in production, in-memory map in JVM tests).
 */
interface IpcPayloadSource {
    fun getInlineJson(): String?

    fun getSharedMemory(): SharedMemoryHandle?

    fun getDeclaredByteLength(): Int
}

data class EncodedIpcPayload(val usedSharedMemory: Boolean, val byteSize: Int)

data class DecodedIpcPayload(val json: String, val usedSharedMemory: Boolean, val byteSize: Int)

/**
 * Transparent IPC payload codec for [SandboxIpcProvider] and [AndroidGuestIpcClient].
 *
 * - Payloads `<= inlineThresholdBytes` (default 128 KB UTF-8) travel inline via `KEY_PAYLOAD_JSON`.
 * - Payloads `> inlineThresholdBytes` are written into a read-only [SharedMemory] ashmem region
 *   and passed as a Binder FD via `KEY_PAYLOAD_SHMEM`, eliminating Android's 1 MB Binder
 *   transaction buffer ceiling (`DeadObjectException` / `TransactionTooLargeException`).
 */
class SandboxIpcPayloadCodec(
    private val transport: SharedMemoryTransport = AndroidSharedMemoryTransport.shared,
    private val inlineThresholdBytes: Int = DEFAULT_INLINE_THRESHOLD_BYTES,
) {
    init {
        require(inlineThresholdBytes >= 0) { "inlineThresholdBytes must be non-negative" }
    }

    fun encode(target: IpcPayloadTarget, payloadJson: String, methodName: String): AppResult<EncodedIpcPayload> {
        val utf8Bytes = payloadJson.toByteArray(Charsets.UTF_8)
        if (utf8Bytes.size <= inlineThresholdBytes) {
            target.putInlineJson(payloadJson)
            return AppResult.Success(EncodedIpcPayload(usedSharedMemory = false, byteSize = utf8Bytes.size))
        }
        return runCatchingResult(
            errorMapper = { cause ->
                EngineError.Binder(
                    serviceName = SERVICE_NAME,
                    methodName = methodName,
                    code = CODE_SHMEM_WRITE_FAILED,
                    message = "Failed to write ${utf8Bytes.size}-byte IPC payload to SharedMemory: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            val handle = transport.write(utf8Bytes)
            target.putSharedMemory(handle, utf8Bytes.size)
            EncodedIpcPayload(usedSharedMemory = true, byteSize = utf8Bytes.size)
        }
    }

    fun decode(source: IpcPayloadSource, methodName: String): AppResult<DecodedIpcPayload> {
        val shmemHandle = source.getSharedMemory()
        if (shmemHandle != null) {
            return decodeSharedMemory(shmemHandle, source.getDeclaredByteLength(), methodName)
        }
        val inline = source.getInlineJson()
        if (inline != null) {
            val bytes = inline.toByteArray(Charsets.UTF_8).size
            return AppResult.Success(DecodedIpcPayload(json = inline, usedSharedMemory = false, byteSize = bytes))
        }
        return AppResult.Failure(
            EngineError.Binder(
                serviceName = SERVICE_NAME,
                methodName = methodName,
                code = CODE_MISSING_PAYLOAD,
                message = "Missing payload_json or payload_shmem in IPC container for $methodName",
            ),
        )
    }

    fun encodeToBundle(bundle: Bundle, payloadJson: String, methodName: String): AppResult<EncodedIpcPayload> =
        encode(BundlePayloadTarget(bundle), payloadJson, methodName)

    fun decodeFromBundle(bundle: Bundle?, methodName: String): AppResult<DecodedIpcPayload> {
        if (bundle == null) {
            return AppResult.Failure(
                EngineError.Binder(
                    serviceName = SERVICE_NAME,
                    methodName = methodName,
                    code = CODE_MISSING_PAYLOAD,
                    message = "Null IPC bundle for $methodName",
                ),
            )
        }
        return decode(BundlePayloadSource(bundle), methodName)
    }

    private fun decodeSharedMemory(
        handle: SharedMemoryHandle,
        declaredLength: Int,
        methodName: String,
    ): AppResult<DecodedIpcPayload> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = SERVICE_NAME,
                methodName = methodName,
                code = CODE_SHMEM_READ_FAILED,
                message = "Failed to read SharedMemory IPC payload for $methodName: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        handle.use { region ->
            val targetLength = if (declaredLength > 0) declaredLength else region.sizeBytes
            require(targetLength in 0..region.sizeBytes) {
                "Invalid SharedMemory payload length $targetLength for region size ${region.sizeBytes}"
            }
            val bytes = if (targetLength == 0) ByteArray(0) else region.readBytes(targetLength)
            DecodedIpcPayload(
                json = String(bytes, Charsets.UTF_8),
                usedSharedMemory = true,
                byteSize = bytes.size,
            )
        }
    }

    companion object {
        const val DEFAULT_INLINE_THRESHOLD_BYTES: Int = 128 * 1024
        const val CODE_MISSING_PAYLOAD: String = "ENG_BINDER_IPC_MISSING_PAYLOAD"
        const val CODE_SHMEM_WRITE_FAILED: String = "ENG_BINDER_SHMEM_WRITE"
        const val CODE_SHMEM_READ_FAILED: String = "ENG_BINDER_SHMEM_READ"
        private const val SERVICE_NAME = "SandboxIpcProvider"
    }
}

internal class AndroidSharedMemoryHandle(internal val sharedMemory: SharedMemory) : SharedMemoryHandle {
    override val sizeBytes: Int
        get() = sharedMemory.size

    override fun readBytes(length: Int): ByteArray {
        val buffer: ByteBuffer = sharedMemory.mapReadOnly()
        return try {
            val out = ByteArray(length)
            buffer.position(0)
            buffer.get(out, 0, length)
            out
        } finally {
            SharedMemory.unmap(buffer)
        }
    }

    override fun close() {
        sharedMemory.close()
    }
}

/**
 * Production Android 15+ [SharedMemoryTransport].
 *
 * Server-side [SharedMemory] handles cannot be closed before `ContentProvider.call()` returns
 * because Binder invokes `SharedMemory.writeToParcel()` during reply serialization. We immediately
 * unmap the server buffer (0 virtual memory retained) and reap old server FDs in a bounded window.
 */
class AndroidSharedMemoryTransport(
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val reapTtlMs: Long = SERVER_FD_REAP_TTL_MS,
    private val maxRetainedHandles: Int = MAX_RETAINED_SERVER_HANDLES,
) : SharedMemoryTransport {
    private data class RetainedHandle(val createdAtMs: Long, val handle: SharedMemory)

    private val lock = Any()
    private val retainedHandles = ArrayDeque<RetainedHandle>()

    override fun write(bytes: ByteArray): SharedMemoryHandle {
        reapExpiredHandles()
        val regionSize = bytes.size.coerceAtLeast(1)
        val sharedMemory = SharedMemory.create(SHMEM_REGION_NAME, regionSize)
        var succeeded = false
        try {
            val buffer = sharedMemory.mapReadWrite()
            try {
                buffer.position(0)
                buffer.put(bytes)
            } finally {
                SharedMemory.unmap(buffer)
            }
            sharedMemory.setProtect(OsConstants.PROT_READ)
            retainForDeferredClose(sharedMemory)
            succeeded = true
            return AndroidSharedMemoryHandle(sharedMemory)
        } finally {
            if (!succeeded) {
                runCatching { sharedMemory.close() }
            }
        }
    }

    private fun retainForDeferredClose(handle: SharedMemory) {
        val now = clockMs()
        val toClose = mutableListOf<SharedMemory>()
        synchronized(lock) {
            drainExpiredLocked(now, toClose)
            retainedHandles.addLast(RetainedHandle(now, handle))
            while (retainedHandles.size > maxRetainedHandles) {
                toClose += retainedHandles.removeFirst().handle
            }
        }
        toClose.forEach { expired -> runCatching { expired.close() } }
    }

    private fun reapExpiredHandles() {
        val now = clockMs()
        val toClose = mutableListOf<SharedMemory>()
        synchronized(lock) {
            drainExpiredLocked(now, toClose)
        }
        toClose.forEach { expired -> runCatching { expired.close() } }
    }

    private fun drainExpiredLocked(now: Long, out: MutableList<SharedMemory>) {
        while (retainedHandles.isNotEmpty() && now - retainedHandles.first().createdAtMs >= reapTtlMs) {
            out += retainedHandles.removeFirst().handle
        }
    }

    companion object {
        val shared: AndroidSharedMemoryTransport = AndroidSharedMemoryTransport()
        private const val SHMEM_REGION_NAME = "modlab-ipc"
        private const val SERVER_FD_REAP_TTL_MS = 15_000L
        private const val MAX_RETAINED_SERVER_HANDLES = 16
    }
}

private class BundlePayloadTarget(private val bundle: Bundle) : IpcPayloadTarget {
    override fun putInlineJson(json: String) {
        bundle.putString(SandboxIpcContract.KEY_PAYLOAD_JSON, json)
    }

    override fun putSharedMemory(handle: SharedMemoryHandle, byteLength: Int) {
        val androidHandle = requireNotNull(handle as? AndroidSharedMemoryHandle) {
            "BundlePayloadTarget requires AndroidSharedMemoryHandle"
        }
        bundle.putParcelable(SandboxIpcContract.KEY_PAYLOAD_SHMEM, androidHandle.sharedMemory)
        bundle.putInt(SandboxIpcContract.KEY_PAYLOAD_SIZE_BYTES, byteLength)
    }
}

private class BundlePayloadSource(private val bundle: Bundle) : IpcPayloadSource {
    override fun getInlineJson(): String? = bundle.getString(SandboxIpcContract.KEY_PAYLOAD_JSON)

    override fun getSharedMemory(): SharedMemoryHandle? {
        val shmem = bundle.getParcelable(SandboxIpcContract.KEY_PAYLOAD_SHMEM, SharedMemory::class.java)
            ?: return null
        return AndroidSharedMemoryHandle(shmem)
    }

    override fun getDeclaredByteLength(): Int = bundle.getInt(SandboxIpcContract.KEY_PAYLOAD_SIZE_BYTES, -1)
}
