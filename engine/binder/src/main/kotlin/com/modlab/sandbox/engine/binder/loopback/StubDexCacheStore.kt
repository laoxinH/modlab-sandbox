package com.modlab.sandbox.engine.binder.loopback

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * Persists generated merged Stub DEX images into a private read-only (`0444`) cache file so
 * [StubSubclassFactory] loads them via standard `dalvik.system.PathClassLoader` instead of
 * `dalvik.system.InMemoryDexClassLoader`.
 *
 * Files are keyed by Android API level and SHA-256 content hash, allowing instant zero-write reuse
 * across guest slot processes (`:p0`..`:p15`) and restarts while honoring Android 14+ read-only
 * DCL (`SecurityException` on writable DEX) constraints.
 */
internal object StubDexCacheStore {
    private const val HASH_HEX_LENGTH = 16
    private const val FILE_PREFIX = "b_"
    private const val FILE_EXTENSION = ".dex"
    private val tempSeq = AtomicLong(0L)

    fun persistReadOnlyDex(cacheDir: File, apiLevel: Int, dexBytes: ByteArray): File {
        if (!cacheDir.isDirectory && !cacheDir.mkdirs() && !cacheDir.isDirectory) {
            throw IOException("Failed to create Stub DEX cache directory: ${cacheDir.absolutePath}")
        }
        val hash = sha256Hex(dexBytes).take(HASH_HEX_LENGTH)
        val target = File(cacheDir, "$FILE_PREFIX${apiLevel}_$hash$FILE_EXTENSION")
        if (isReusableReadOnlyDex(target, dexBytes.size)) {
            return target
        }

        val tempName = ".tmp_${apiLevel}_${hash}_${System.nanoTime()}_${tempSeq.incrementAndGet()}"
        val tempFile = File(cacheDir, tempName)
        return try {
            tempFile.writeBytes(dexBytes)
            hardenReadOnly(tempFile)
            commitAtomically(tempFile, target, dexBytes.size)
        } catch (ex: IOException) {
            tempFile.delete()
            throw ex
        }
    }

    internal fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val chars = CharArray(digest.size * 2)
        val hex = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    private fun isReusableReadOnlyDex(file: File, expectedLength: Int): Boolean {
        if (!file.isFile || file.length() != expectedLength.toLong()) return false
        if (file.canWrite()) {
            hardenReadOnly(file)
        }
        return !file.canWrite()
    }

    private fun commitAtomically(tempFile: File, target: File, expectedLength: Int): File {
        if (tempFile.renameTo(target)) {
            hardenReadOnly(target)
            return target
        }
        if (isReusableReadOnlyDex(target, expectedLength)) {
            tempFile.delete()
            return target
        }
        if (target.exists()) {
            target.setWritable(true)
            target.delete()
            if (tempFile.renameTo(target)) {
                hardenReadOnly(target)
                return target
            }
        }
        tempFile.delete()
        throw IOException("Failed to atomically commit read-only Stub DEX: ${target.absolutePath}")
    }

    private fun hardenReadOnly(file: File) {
        file.setReadable(true, false)
        file.setExecutable(false, false)
        file.setWritable(false, false)
        file.setReadOnly()
    }
}
