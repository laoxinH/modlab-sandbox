package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.ParcelFileDescriptor
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.engine.binder.proxies.VirtualPackageInstallerDelegate
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.stagingDir
import com.modlab.sandbox.engine.sandbox.process.SandboxInstallContract
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Guest-side `PackageInstaller.Session` backend implementing [VirtualPackageInstallerDelegate].
 *
 * Allows modern guest apps (which use `PackageInstaller.createSession` -> `openWrite` -> `commit`)
 * to write single or split APK streams into `<sandboxRoot>/staging/pi_session_<id>/` and hand off
 * seamlessly to ModLab's host `SandboxPackageInstallActivity` without invoking Android's system
 * installer.
 */
internal class GuestPackageInstallerDelegate(
    private val hostPackageName: String,
    private val guestPackageName: String,
    private val userId: Int,
    private val pathLayout: SandboxPathLayout,
    private val contextProvider: () -> Context?,
    private val launchInstaller: (Context, Intent) -> Unit = { ctx, intent -> ctx.startActivity(intent) },
    private val logger: ModLabLogger = NoOpModLabLogger,
) : VirtualPackageInstallerDelegate {
    private val nextSessionId = AtomicInteger(VIRTUAL_SESSION_ID_BASE)
    private val sessions = ConcurrentHashMap<Int, VirtualSessionRecord>()

    override fun createSession(
        params: PackageInstaller.SessionParams?,
        installerPackageName: String?,
        userId: Int,
    ): Int {
        val sessionId = nextSessionId.getAndIncrement()
        val dir = File(pathLayout.stagingDir(), "pi_session_$sessionId").apply { mkdirs() }
        sessions[sessionId] = VirtualSessionRecord(
            sessionId = sessionId,
            stagingDir = dir,
            installerPackageName = installerPackageName?.takeIf { it.isNotBlank() } ?: guestPackageName,
        )
        logger.i(
            TAG,
            "Created virtual PackageInstaller session",
            mapOf("sessionId" to sessionId.toString(), "guestPackage" to guestPackageName),
        )
        return sessionId
    }

    override fun isVirtualSession(sessionId: Int): Boolean = sessions.containsKey(sessionId)

    override fun openWrite(sessionId: Int, name: String, offsetBytes: Long, lengthBytes: Long): ParcelFileDescriptor? {
        val session = sessions[sessionId] ?: return null
        val file = resolveSessionFile(session.stagingDir, name)
        file.parentFile?.mkdirs()
        return runCatching {
            VirtualSessionFileBridge.openWriteDescriptor(
                file = file,
                offsetBytes = offsetBytes,
                lengthBytes = lengthBytes,
                onPumpStarted = { latch -> session.activeBridges.add(latch) },
            )
        }.onFailure { cause ->
            logger.w(TAG, "Failed opening virtual PackageInstaller write stream", mapOf("name" to name), cause)
        }.getOrNull()
    }

    override fun openRead(sessionId: Int, name: String): ParcelFileDescriptor? {
        val session = sessions[sessionId] ?: return null
        val file = resolveSessionFile(session.stagingDir, name)
        if (!file.isFile) return null
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }.getOrNull()
    }

    override fun getNames(sessionId: Int): Array<String> {
        val session = sessions[sessionId] ?: return emptyArray()
        return session.stagingDir.listFiles { f -> f.isFile }?.map { it.name }?.sorted()?.toTypedArray()
            ?: emptyArray()
    }

    override fun removeSplit(sessionId: Int, splitName: String) {
        val session = sessions[sessionId] ?: return
        resolveSessionFile(session.stagingDir, splitName).delete()
    }

    override fun commitSession(sessionId: Int, statusReceiver: IntentSender?) {
        val session = sessions.remove(sessionId) ?: return
        VirtualSessionFileBridge.awaitAll(session.activeBridges)
        val apkFiles = session.stagingDir.listFiles { f -> f.isFile && f.length() > 0L }
            ?.sortedBy { it.name }
            .orEmpty()
        if (apkFiles.isEmpty()) {
            cleanupDir(session.stagingDir)
            sendFailureStatus(statusReceiver, "No APK payloads written to PackageInstaller session $sessionId")
            return
        }
        val (baseApk, splits) = partitionBaseAndSplits(apkFiles)
        val context = contextProvider()
        if (context == null) {
            cleanupDir(session.stagingDir)
            sendFailureStatus(statusReceiver, "Guest context unavailable for in-sandbox installer launch")
            return
        }
        val intent = SandboxInstallContract.createInstallerActivityIntent(
            hostPackageName = hostPackageName,
            apkPath = baseApk.absolutePath,
            userId = userId,
            callingPackageName = session.installerPackageName,
            splitApkPaths = splits.map { it.absolutePath },
            cleanupPath = session.stagingDir.absolutePath,
            statusReceiver = statusReceiver,
        )
        runCatching { launchInstaller(context, intent) }.onFailure { cause ->
            cleanupDir(session.stagingDir)
            logger.e(
                TAG,
                "Failed launching SandboxPackageInstallActivity from PackageInstaller.commit",
                emptyMap(),
                cause,
            )
            sendFailureStatus(statusReceiver, "Failed to launch ModLab installer: ${cause.message}")
        }
    }

    override fun abandonSession(sessionId: Int) {
        val session = sessions.remove(sessionId) ?: return
        cleanupDir(session.stagingDir)
    }

    internal fun partitionBaseAndSplits(files: List<File>): Pair<File, List<File>> {
        val explicitBase = files.firstOrNull { file ->
            file.name.equals("base.apk", ignoreCase = true) ||
                file.name.equals("base", ignoreCase = true)
        }
        val base = explicitBase ?: files.maxBy { it.length() }
        val splits = files.filter { it !== base }
        return base to splits
    }

    private fun resolveSessionFile(stagingDir: File, rawName: String): File {
        val sanitized = rawName.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "base.apk" }
        val fileName = if (sanitized.endsWith(".apk", ignoreCase = true)) sanitized else "$sanitized.apk"
        return File(stagingDir, fileName)
    }

    private fun sendFailureStatus(statusReceiver: IntentSender?, message: String) {
        val receiver = statusReceiver ?: return
        val context = contextProvider() ?: return
        val fillIn = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message)
        }
        runCatching { receiver.sendIntent(context, 0, fillIn, null, null) }
    }

    private fun cleanupDir(dir: File) {
        if (!dir.exists()) return
        runCatching {
            dir.walkBottomUp().forEach { entry -> entry.setWritable(true) }
            dir.deleteRecursively()
        }
    }

    private data class VirtualSessionRecord(
        val sessionId: Int,
        val stagingDir: File,
        val installerPackageName: String,
        val activeBridges: CopyOnWriteArrayList<CountDownLatch> = CopyOnWriteArrayList(),
    )

    companion object {
        private const val TAG = "GuestPkgInstaller"
        private const val VIRTUAL_SESSION_ID_BASE = 0x4000_0000
    }
}
