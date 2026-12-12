package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class CrashGuardRecord(val packageName: String, val launchTimestampsMs: List<Long> = emptyList())

sealed interface CrashLoopDecision {
    data class Allow(val attemptCount: Int) : CrashLoopDecision

    data class Trip(val attemptCount: Int, val windowMs: Long) : CrashLoopDecision
}

/**
 * File-backed cold-start crash-loop circuit breaker shared across restarts of a `:p0`..`:p15`
 * guest slot process (`<sandboxRoot>/ipc/slot_<N>_crash_guard.json`).
 *
 * Prevents infinite AMS restart black-screen loops when a packed/hardened guest process
 * (such as NetEase YiDun `libnesec.so`) exits immediately after launch.
 */
class CrashLoopCircuitBreaker(
    private val pathLayout: SandboxPathLayout,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val tripThreshold: Int = DEFAULT_TRIP_THRESHOLD,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    @Synchronized
    fun recordAndEvaluate(slotIndex: Int, packageName: String): CrashLoopDecision {
        val now = clockMs()
        val cutoff = now - windowMs
        val existing = readRecord(slotIndex)
        val prior = if (existing != null && existing.packageName == packageName) {
            existing.launchTimestampsMs.filter { ts -> ts >= cutoff && ts <= now }
        } else {
            emptyList()
        }
        val updated = prior + now
        writeRecord(slotIndex, CrashGuardRecord(packageName = packageName, launchTimestampsMs = updated))
        return if (updated.size >= tripThreshold) {
            CrashLoopDecision.Trip(attemptCount = updated.size, windowMs = windowMs)
        } else {
            CrashLoopDecision.Allow(attemptCount = updated.size)
        }
    }

    @Synchronized
    fun reset(slotIndex: Int) {
        val file = guardFile(slotIndex)
        if (file.exists()) {
            file.delete()
        }
    }

    @Synchronized
    fun markStabilized(slotIndex: Int, packageName: String) {
        val existing = readRecord(slotIndex)
        if (existing == null || existing.packageName == packageName) {
            reset(slotIndex)
        }
    }

    private fun readRecord(slotIndex: Int): CrashGuardRecord? {
        val file = guardFile(slotIndex)
        if (!file.isFile || !file.canRead()) return null
        return runCatching {
            json.decodeFromString<CrashGuardRecord>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun writeRecord(slotIndex: Int, record: CrashGuardRecord) {
        runCatching {
            val dir = File(pathLayout.sandboxRoot, IPC_DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
            val target = guardFile(slotIndex)
            val temp = File(dir, "${target.name}.tmp")
            temp.writeText(json.encodeToString(record), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }

    private fun guardFile(slotIndex: Int): File =
        File(File(pathLayout.sandboxRoot, IPC_DIR_NAME), "slot_${slotIndex}_crash_guard.json")

    companion object {
        const val DEFAULT_WINDOW_MS = 10_000L
        const val DEFAULT_TRIP_THRESHOLD = 3
        const val CODE_CRASH_LOOP_TRIPPED = "ENG_PROC_CRASH_LOOP"
        private const val IPC_DIR_NAME = "ipc"
    }
}
