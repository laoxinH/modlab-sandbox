package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.stagingDir
import com.modlab.sandbox.engine.sandbox.process.SandboxInstallContract
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Path

class GuestPackageInstallInterceptorTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `isPackageInstallIntent detects ACTION_VIEW apk mime, apk suffix, and ACTION_INSTALL_PACKAGE`() {
        val apkUri = mockUri("content", "/cache/update.apk", "update.apk")
        val mimeIntent = mockIntent(
            action = Intent.ACTION_VIEW,
            type = SandboxInstallContract.APK_MIME_TYPE,
            data = mockUri("content", "/downloads/1234", "1234"),
        )
        val suffixIntent = mockIntent(action = Intent.ACTION_VIEW, type = null, data = apkUri)

        @Suppress("DEPRECATION")
        val legacyInstallIntent = mockIntent(action = Intent.ACTION_INSTALL_PACKAGE, type = null, data = apkUri)
        val webIntent = mockIntent(
            action = Intent.ACTION_VIEW,
            type = "text/html",
            data = mockUri("https", "/download", "download"),
        )

        assertTrue(GuestPackageInstallInterceptor.isPackageInstallIntent(mimeIntent))
        assertTrue(GuestPackageInstallInterceptor.isPackageInstallIntent(suffixIntent))
        assertTrue(GuestPackageInstallInterceptor.isPackageInstallIntent(legacyInstallIntent))
        assertFalse(GuestPackageInstallInterceptor.isPackageInstallIntent(webIntent))
    }

    @Test
    fun `matchesPackageInstall generically intercepts any external installer while excluding sandbox and guests`() {
        val apkUri = mockUri("content", "/cache/update.apk", "update.apk")
        val systemInstaller = mockIntent(
            action = Intent.ACTION_VIEW,
            type = SandboxInstallContract.APK_MIME_TYPE,
            data = apkUri,
            componentPackage = "com.google.android.packageinstaller",
        )
        val customOemInstaller = mockIntent(
            action = Intent.ACTION_VIEW,
            type = SandboxInstallContract.APK_MIME_TYPE,
            data = apkUri,
            componentPackage = "com.vendor.custom.installer",
            componentClass = "com.vendor.custom.installer.InstallActivity",
        )
        val selfInstaller = mockIntent(
            action = Intent.ACTION_VIEW,
            type = SandboxInstallContract.APK_MIME_TYPE,
            data = apkUri,
            componentPackage = "com.modlab.sandbox",
            componentClass = SandboxInstallContract.INSTALLER_ACTIVITY_CLASS,
        )
        val guestComponent = mockIntent(
            action = Intent.ACTION_VIEW,
            type = SandboxInstallContract.APK_MIME_TYPE,
            data = apkUri,
            componentPackage = "com.demo.guest",
            componentClass = "com.demo.guest.ApkPreviewActivity",
        )
        val interceptor = GuestPackageInstallInterceptor(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.demo.guest",
            userId = 0,
            pathLayout = SandboxPathLayout(tempDir.resolve("sandbox_match").toString()),
            isInstalledGuestPackage = { it == "com.demo.guest" || it == "com.demo.sibling" },
        )

        assertTrue(interceptor.matchesPackageInstall(systemInstaller))
        assertTrue(interceptor.matchesPackageInstall(customOemInstaller))
        assertFalse(interceptor.matchesPackageInstall(selfInstaller))
        assertFalse(interceptor.matchesPackageInstall(guestComponent))
    }

    @Test
    fun `matchesPackageInstall intercepts suffix-less content URI via resolvedType and ContentResolver fallback`() {
        val opaqueUri = mockUri("content", "/downloads/42", "42")
        val noTypeIntent = mockIntent(action = Intent.ACTION_VIEW, type = null, data = opaqueUri)
        val resolver = mockk<ContentResolver>(relaxed = true) {
            every { getType(opaqueUri) } returns SandboxInstallContract.APK_MIME_TYPE
        }
        val context = mockk<Context>(relaxed = true) {
            every { contentResolver } returns resolver
        }
        val layout = SandboxPathLayout(tempDir.resolve("sandbox_mime").toString())

        val withoutContext = GuestPackageInstallInterceptor(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.demo.guest",
            userId = 0,
            pathLayout = layout,
        )
        assertFalse(withoutContext.matchesPackageInstall(noTypeIntent, resolvedType = null))
        assertTrue(
            withoutContext.matchesPackageInstall(
                noTypeIntent,
                resolvedType = SandboxInstallContract.APK_MIME_TYPE,
            ),
        )

        val withContext = GuestPackageInstallInterceptor(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.demo.guest",
            userId = 0,
            pathLayout = layout,
            contextProvider = { context },
        )
        assertTrue(withContext.matchesPackageInstall(noTypeIntent, resolvedType = null))
    }

    @Test
    fun `stageApkFromUri stages valid zip APK from file URI and rejects non-zip payload`() {
        val layout = SandboxPathLayout(tempDir.resolve("sandbox").toString())
        val interceptor = GuestPackageInstallInterceptor(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.demo.guest",
            userId = 1,
            pathLayout = layout,
        )
        val validApk = tempDir.resolve("update.apk").toFile().apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x01))
        }
        val corruptApk = tempDir.resolve("corrupt.apk").toFile().apply {
            writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03))
        }

        val stagedValid = interceptor.stageApkFromUri(mockUri("file", validApk.absolutePath, "update.apk"))
        assertNotNull(stagedValid)
        assertTrue(stagedValid!!.isFile)
        assertEquals(validApk.length(), stagedValid.length())

        val stagedInvalid = interceptor.stageApkFromUri(mockUri("file", corruptApk.absolutePath, "corrupt.apk"))
        assertNull(stagedInvalid)
    }

    @Test
    fun `GuestPackageInstallerDelegate partitions base and splits and cleans up abandoned session`() {
        val layout = SandboxPathLayout(tempDir.resolve("sandbox_pi").toString())
        val context = mockk<Context>(relaxed = true)
        val delegate = GuestPackageInstallerDelegate(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.demo.store",
            userId = 0,
            pathLayout = layout,
            contextProvider = { context },
        )
        val sessionId = delegate.createSession(null, "com.demo.store", 0)
        assertTrue(delegate.isVirtualSession(sessionId))
        val sessionDir = File(layout.stagingDir(), "pi_session_$sessionId")
        assertTrue(sessionDir.isDirectory)

        val base = File(sessionDir, "base.apk").apply { writeBytes(ByteArray(32)) }
        val split = File(sessionDir, "config.arm64_v8a.apk").apply { writeBytes(ByteArray(64)) }
        val (pickedBase, pickedSplits) = delegate.partitionBaseAndSplits(listOf(split, base))
        assertEquals(base.name, pickedBase.name)
        assertEquals(listOf(split.name), pickedSplits.map { it.name })

        delegate.abandonSession(sessionId)
        assertFalse(delegate.isVirtualSession(sessionId))
        assertFalse(sessionDir.exists())
    }

    @Test
    fun `VirtualSessionFileBridge decodes CMD_WRITE, CMD_FSYNC, CMD_CLOSE frames and emits 8-byte ACKs`() {
        val payload = "PK\u0003\u0004virtual-apk-bytes".toByteArray()
        val clientOut = ByteArrayOutputStream()
        DataOutputStream(clientOut).use { out ->
            out.writeInt(VirtualSessionFileBridge.CMD_WRITE)
            out.writeInt(payload.size)
            out.write(payload)
            out.writeInt(VirtualSessionFileBridge.CMD_FSYNC)
            out.writeInt(0)
            out.writeInt(VirtualSessionFileBridge.CMD_CLOSE)
            out.writeInt(0)
        }
        val targetFile = tempDir.resolve("bridged_base.apk").toFile()
        val serverReplies = ByteArrayOutputStream()
        RandomAccessFile(targetFile, "rw").use { raf ->
            VirtualSessionFileBridge.pumpStreamProtocol(
                inputStream = ByteArrayInputStream(clientOut.toByteArray()),
                outputStream = serverReplies,
                target = raf,
            )
        }

        assertEquals(payload.decodeToString(), targetFile.readBytes().decodeToString())
        DataInputStream(ByteArrayInputStream(serverReplies.toByteArray())).use { ack ->
            assertEquals(VirtualSessionFileBridge.CMD_FSYNC, ack.readInt())
            assertEquals(0, ack.readInt())
            assertEquals(VirtualSessionFileBridge.CMD_CLOSE, ack.readInt())
            assertEquals(0, ack.readInt())
        }
    }

    private fun mockUri(scheme: String, path: String, lastSegment: String): Uri = mockk(relaxed = true) {
        every { this@mockk.scheme } returns scheme
        every { this@mockk.path } returns path
        every { this@mockk.lastPathSegment } returns lastSegment
    }

    private fun mockIntent(
        action: String,
        type: String?,
        data: Uri?,
        componentPackage: String? = null,
        componentClass: String = "com.example.Activity",
    ): Intent = mockk(relaxed = true) {
        every { this@mockk.action } returns action
        every { this@mockk.type } returns type
        every { this@mockk.data } returns data
        every { this@mockk.clipData } returns null
        every { this@mockk.component } returns componentPackage?.let { pkg ->
            mockk<ComponentName>(relaxed = true) {
                every { packageName } returns pkg
                every { className } returns componentClass
            }
        }
    }
}
