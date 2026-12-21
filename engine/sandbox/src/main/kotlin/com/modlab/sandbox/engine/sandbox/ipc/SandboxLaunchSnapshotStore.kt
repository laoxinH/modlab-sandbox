package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Atomic file-backed snapshot store shared between host and `:p0`..`:p15` slot processes
 * inside the app-private sandbox directory (`<sandboxRoot>/ipc/slot_<N>_launch.json`).
 *
 * Acts as a reliable fallback if `ContentProvider.call()` IPC is unavailable during early cold start.
 */
class SandboxLaunchSnapshotStore(
    private val pathLayout: SandboxPathLayout,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    fun write(bundle: GuestLaunchBundle): AppResult<File> = runCatchingResult(
        errorMapper = { cause ->
            AppError.Storage(
                location = snapshotFile(bundle.slotIndex).absolutePath,
                code = CODE_SNAPSHOT_WRITE_FAILED,
                message = "Failed to persist launch snapshot for slot ${bundle.slotIndex}: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val dir = ipcDir()
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("Failed to create IPC snapshot directory: ${dir.absolutePath}")
        }
        val target = snapshotFile(bundle.slotIndex)
        val temp = File(dir, "${target.name}.tmp")
        temp.writeText(json.encodeToString(bundle), Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        target
    }

    fun read(slotIndex: Int): AppResult<GuestLaunchBundle?> = runCatchingResult(
        errorMapper = { cause ->
            AppError.Storage(
                location = snapshotFile(slotIndex).absolutePath,
                code = CODE_SNAPSHOT_READ_FAILED,
                message = "Failed to read launch snapshot for slot $slotIndex: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val target = snapshotFile(slotIndex)
        if (!target.exists() || !target.isFile) {
            null
        } else {
            json.decodeFromString<GuestLaunchBundle>(target.readText(Charsets.UTF_8))
        }
    }

    fun clear(slotIndex: Int) {
        val target = snapshotFile(slotIndex)
        if (target.exists()) {
            target.delete()
        }
    }

    fun clearByPackage(packageName: String, userId: Int): Int {
        val dir = ipcDir()
        if (!dir.isDirectory) return 0
        var removed = 0
        dir.listFiles { file ->
            file.isFile && file.name.startsWith("slot_") && file.name.endsWith("_launch.json")
        }.orEmpty().forEach { file ->
            val bundle = runCatching {
                json.decodeFromString<GuestLaunchBundle>(file.readText(Charsets.UTF_8))
            }.getOrNull()
            if (bundle != null &&
                bundle.packageRecord.packageName == packageName &&
                bundle.packageRecord.userId == userId &&
                file.delete()
            ) {
                removed++
            }
        }
        return removed
    }

    private fun ipcDir(): File = File(pathLayout.sandboxRoot, IPC_DIR_NAME)

    private fun snapshotFile(slotIndex: Int): File = File(ipcDir(), "slot_${slotIndex}_launch.json")

    companion object {
        const val CODE_SNAPSHOT_WRITE_FAILED = "APP_STORE_IPC_WRITE"
        const val CODE_SNAPSHOT_READ_FAILED = "APP_STORE_IPC_READ"
        private const val IPC_DIR_NAME = "ipc"
    }
}
