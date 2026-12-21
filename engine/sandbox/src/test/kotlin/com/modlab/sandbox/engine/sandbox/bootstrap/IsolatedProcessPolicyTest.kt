package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.pm.ServiceInfo
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class IsolatedProcessPolicyTest {
    @Test
    fun `isIsolatedProcess and deny prefixes activate strictly for isolatedProcess services`() {
        val pkg = "com.example.demo"
        val record = VirtualPackageRecord(
            packageName = pkg,
            label = "Demo",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "/sandbox/users/0/app/$pkg/base.apk",
            nativeLibDir = "/sandbox/users/0/lib/arm64-v8a/$pkg",
            components = listOf(
                VirtualComponentRecord(
                    packageName = pkg,
                    className = "$pkg.MainService",
                    kind = VirtualComponentKind.SERVICE,
                    processName = pkg,
                    flags = 0,
                ),
                VirtualComponentRecord(
                    packageName = pkg,
                    className = "$pkg.IsoService",
                    kind = VirtualComponentKind.SERVICE,
                    processName = "$pkg:iso_worker",
                    flags = ServiceInfo.FLAG_ISOLATED_PROCESS,
                ),
            ),
        )
        val layout = SandboxPathLayout("/data/user/0/com.modlab.sandbox/files/modlab_sandbox")
        val step = DefaultNativeIoBootstrapStep()

        val normalReq = GuestBootstrapRequest(
            hostPackageName = "com.modlab.sandbox",
            packageRecord = record,
            slotIndex = 0,
            sandboxRoot = layout.sandboxRoot,
            targetProcessName = pkg,
        )
        assertFalse(normalReq.isIsolatedProcess)
        assertEquals(-1, step.computeIsolatedUid(normalReq))
        assertTrue(step.buildIsolatedDenyPrefixes(layout, normalReq).isEmpty())

        val isoReq = normalReq.copy(slotIndex = 1, targetProcessName = "$pkg:iso_worker")
        assertTrue(isoReq.isIsolatedProcess)
        assertEquals(99001, step.computeIsolatedUid(isoReq))
        val deny = step.buildIsolatedDenyPrefixes(layout, isoReq)
        assertTrue("/data/user/0/$pkg" in deny)
        assertTrue("/data/data/$pkg" in deny)
        assertTrue("/data/user_de/0/$pkg" in deny)
        assertTrue(layout.dataDir(0, pkg) in deny)
        assertTrue(layout.cacheDir(0, pkg) in deny)
        assertTrue(layout.externalDataDir(0, pkg) in deny)
    }

    @Test
    fun `isSafeRealNativeLibDir rejects empty dirs and dirs containing shadowhook`(@TempDir tempDir: File) {
        assertFalse(NativeLibExtractor.isSafeRealNativeLibDir(tempDir.absolutePath))

        File(tempDir, "libbusiness.so").writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
        assertTrue(NativeLibExtractor.isSafeRealNativeLibDir(tempDir.absolutePath))

        File(tempDir, "libshadowhook.so").writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
        assertFalse(NativeLibExtractor.isSafeRealNativeLibDir(tempDir.absolutePath))
    }
}
