package com.modlab.sandbox.engine.sandbox.path

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.nativeio.IoPathMatcher
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.SandboxIoConfig
import com.modlab.sandbox.engine.nativeio.SandboxIoRuleBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SandboxPathLayoutTest {
    private val layout = SandboxPathLayout("/data/user/0/com.modlab.sandbox/files/modlab_sandbox///")

    @Test
    fun `computes deterministic app data cache arm64 lib and modules paths`() {
        val pkg = "com.example.guest"
        assertEquals("/data/user/0/com.modlab.sandbox/files/modlab_sandbox", layout.sandboxRoot)
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/app/com.example.guest",
            layout.appDir(0, pkg),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/app/com.example.guest/base.apk",
            layout.baseApkPath(0, pkg),
        )
        assertEquals(
            "${layout.appDir(0, pkg)}/split_config.arm64_v8a.apk",
            layout.splitApkPath(0, pkg, "config.arm64_v8a"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/data/com.example.guest",
            layout.dataDir(0, pkg),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/cache/com.example.guest",
            layout.cacheDir(0, pkg),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/lib/arm64-v8a/com.example.guest",
            layout.nativeLibDir(0, pkg),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/modules",
            layout.modulesDir(),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/modules/com.modlab.xposed.demo/base.apk",
            layout.moduleApkPath("com.modlab.xposed.demo"),
        )
    }

    @Test
    fun `separates multi-user paths cleanly`() {
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/10/data/com.example.guest",
            layout.dataDir(10, "com.example.guest"),
        )
    }

    @Test
    fun `rejects invalid package names and negative user ids`() {
        assertThrows(IllegalArgumentException::class.java) {
            layout.dataDir(0, "../escape")
        }
        assertThrows(IllegalArgumentException::class.java) {
            layout.dataDir(-1, "com.example.guest")
        }
        val badPkgResult = layout.toSandboxIoConfig("bad/pkg", userId = 0)
        val failure = assertInstanceOf(AppResult.Failure::class.java, badPkgResult)
        assertInstanceOf(AppError.Validation::class.java, failure.error)
    }

    @Test
    fun `toSandboxIoConfig integrates with SandboxIoRuleBuilder for anti-recursive redirection`() {
        val configResult = layout.toSandboxIoConfig(
            packageName = "com.example.guest",
            userId = 0,
            hostPid = 4321,
            exemptPrefixes = setOf("/sdcard/DCIM"),
        )
        val config = assertInstanceOf(AppResult.Success::class.java, configResult).data as SandboxIoConfig
        val snapshotResult = SandboxIoRuleBuilder.forGuestApp(config)
        val snapshot = assertInstanceOf(AppResult.Success::class.java, snapshotResult).data as IoRuleSnapshot
        val matcher = IoPathMatcher(snapshot)

        assertEquals(
            "${layout.dataDir(0, "com.example.guest")}/shared_prefs/app.xml",
            matcher.resolve("/data/data/com.example.guest/shared_prefs/app.xml"),
        )
        assertEquals(
            "${layout.nativeLibDir(0, "com.example.guest")}/libdemo.so",
            matcher.resolve("/data/user/0/com.example.guest/lib/libdemo.so"),
        )
        assertTrue(matcher.isRedirected("/proc/4321/cmdline"))
        assertFalse(matcher.isRedirected("${layout.dataDir(0, "com.example.guest")}/files/db"))
        assertFalse(matcher.isRedirected("/sdcard/DCIM/photo.jpg"))
        assertEquals(
            "${layout.externalCacheDir(0, "com.example.guest")}/image",
            matcher.resolve("/storage/emulated/0/Android/data/com.example.guest/cache/image"),
        )
        assertEquals(
            "${layout.externalFilesDir(0, "com.example.guest")}/video",
            matcher.resolve("/storage/self/primary/Android/data/com.example.guest/files/video"),
        )
    }

    @Test
    fun `guestDirectoriesToProvision includes external files cache and obb directories`() {
        val dirs = layout.guestDirectoriesToProvision(0, "tv.danmaku.bili")
        assertTrue(dirs.contains(layout.externalDataDir(0, "tv.danmaku.bili")))
        assertTrue(dirs.contains(layout.externalFilesDir(0, "tv.danmaku.bili")))
        assertTrue(dirs.contains(layout.externalCacheDir(0, "tv.danmaku.bili")))
        assertTrue(dirs.contains(layout.externalObbDir(0, "tv.danmaku.bili")))
        assertTrue(dirs.contains("${layout.profilesDir()}/cur/0/tv.danmaku.bili"))
        assertTrue(dirs.contains("${layout.profilesDir()}/ref/0/tv.danmaku.bili"))
    }

    @Test
    fun `appIconFile resolves per-user icon png path under appDir`() {
        val primaryIcon = layout.appIconFile(0, "tv.danmaku.bili")
        val cloneIcon = layout.appIconFile(2, "tv.danmaku.bili")
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/app/tv.danmaku.bili/icon.png",
            primaryIcon.path.replace('\\', '/'),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/2/app/tv.danmaku.bili/icon.png",
            cloneIcon.path.replace('\\', '/'),
        )
    }
}
