package com.modlab.sandbox.engine.sandbox.diagnostics

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

class LaunchCrashLogExportTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `recorder persists launch timeline, activity breadcrumbs, and re-wraps third-party crash SDK handler`() {
        var now = 1_700_000_000_000L
        val recorder = GuestCrashAndLaunchLogRecorder(
            logsDir = tempDir.resolve("logs").toFile(),
            clock = { now++ },
            pidProvider = { 4321 },
        )
        val metadata = GuestCrashMetadata(
            packageName = "com.demo.video",
            versionName = "3.2.0",
            versionCode = 320L,
            userId = 0,
            slotIndex = 1,
            processName = "com.demo.video",
        )
        recorder.recordLaunchEvent("com.demo.video", 0, 1, "BOOTSTRAP_START", "v3.2.0(320)")
        recorder.recordLaunchEvent("com.other.app", 0, 2, "BOOTSTRAP_START", "v1.0.0(1)")
        recorder.recordBreadcrumb("com.demo.video.SplashActivity", "RESUMED")
        recorder.recordBreadcrumb("com.demo.video.PlayerActivity", "RESUMED")

        val previousDefault = Thread.getDefaultUncaughtExceptionHandler()
        val sdkInvocations = AtomicInteger(0)
        try {
            // Install ModLab handler, simulate third-party crash SDK (e.g. Bugly) overwriting it post-splash,
            // then re-ensure ModLab stays outermost.
            recorder.ensureOutermostUncaughtExceptionHandler(metadata)
            val modlabInner = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                sdkInvocations.incrementAndGet()
                modlabInner?.uncaughtException(t, e)
            }
            recorder.ensureOutermostUncaughtExceptionHandler(metadata)

            val boom = IllegalStateException("Post-splash decoder failure")
            Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(Thread.currentThread(), boom)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousDefault)
        }

        assertEquals(1, sdkInvocations.get())
        val crashes = recorder.readRecentCrashes("com.demo.video")
        assertEquals(1, crashes.size)
        val crashText = crashes.first().content
        assertTrue(crashText.contains("Post-splash decoder failure"))
        assertTrue(crashText.contains("com.demo.video.SplashActivity"))
        assertTrue(crashText.contains("com.demo.video.PlayerActivity"))

        val filteredEvents = recorder.readRecentLaunchEvents("com.demo.video")
        assertTrue(filteredEvents.any { it.contains("BOOTSTRAP_START") })
        assertTrue(filteredEvents.any { it.contains("UNCAUGHT_CRASH") })
        assertFalse(filteredEvents.any { it.contains("com.other.app") })
    }

    @Test
    fun `exportLaunchCrashReport combines stored crashes, crash buffer, native exit reasons, and redacts secrets`() =
        runTest {
            val logsDir = tempDir.resolve("export_logs").toFile().apply { mkdirs() }
            val recorder = GuestCrashAndLaunchLogRecorder(
                logsDir = logsDir,
                clock = { 1_700_000_005_000L },
                pidProvider = { 8888 },
            )
            val metadata = GuestCrashMetadata("com.demo.social", "9.1.0", 910L, 0, 0, "com.demo.social")
            recorder.recordBreadcrumb("com.demo.social.HomeActivity", "RESUMED")
            recorder.recordUncaughtCrash(metadata, "main", RuntimeException("NullPointer in feed card"))
            logsDir.resolve("native_crash_com.demo.social_1700000006000.log").writeText(
                """
                === ModLab Guest Native Signal Crash ===
                Signal: SIGSEGV (11) | si_code: 1 (SEGV_MAPERR) | fault_addr: 0x0000000000000018
                #00 pc 0x0000000000012340 /data/user/0/libsocial.so
                """.trimIndent(),
            )
            logsDir.resolve("native_crash_com.other.app_1700000007000.log").writeText("OTHER_NATIVE_CRASH")

            val provider = buildSampleDiagnosticsProvider(recorder)
            val result = provider.exportLaunchCrashReport("com.demo.social", userId = 0)
            assertTrue(result is AppResult.Success)
            val report = (result as AppResult.Success).data

            assertTrue(report.contains("Xiaomi Xiaomi 2410DPN6CC"))
            assertTrue(report.contains("Target App: Social Demo | pkg=com.demo.social"))
            assertTrue(report.contains("NullPointer in feed card"))
            assertTrue(report.contains("com.demo.social.HomeActivity"))
            assertTrue(report.contains("Captured Guest C++ Native Signal Crashes (1)"))
            assertTrue(report.contains("SEGV_MAPERR"))
            assertTrue(report.contains("libsocial.so"))
            assertFalse(report.contains("OTHER_NATIVE_CRASH"))
            assertTrue(report.contains("Android Crash Logcat Buffer"))
            assertTrue(report.contains("FATAL EXCEPTION: main"))
            assertTrue(report.contains("Native crash SIGSEGV in libdemo.so"))
            assertTrue(report.contains("#00 pc 00001234 libdemo.so"))
            assertTrue(report.contains("Hooked feed adapter"))
            assertFalse(report.contains("super-secret-jwt-12345"))
            assertFalse(report.contains("secret-cookie-value"))
            assertTrue(report.contains("<REDACTED>"))
        }

    @Test
    fun `readRecentNativeCrashes prunes retained native crash dumps to configured cap`() {
        val logsDir = tempDir.resolve("prune_native_logs").toFile().apply { mkdirs() }
        val total = GuestCrashAndLaunchLogRecorder.MAX_RETAINED_CRASH_FILES + 5
        for (i in 0 until total) {
            val file = logsDir.resolve("native_crash_com.demo.app_${1_700_000_000_000L + i}.log")
            file.writeText("dump #$i")
            file.setLastModified(1_700_000_000_000L + i * 1_000L)
        }
        val recorder = GuestCrashAndLaunchLogRecorder(logsDir = logsDir)

        val recent = recorder.readRecentNativeCrashes("com.demo.app", maxFiles = 3)
        assertEquals(3, recent.size)
        assertTrue(recent.first().content.contains("dump #${total - 1}"))

        val remaining = logsDir.listFiles { f -> f.name.startsWith("native_crash_") }.orEmpty()
        assertEquals(GuestCrashAndLaunchLogRecorder.MAX_RETAINED_CRASH_FILES, remaining.size)
    }

    private suspend fun buildSampleDiagnosticsProvider(
        recorder: GuestCrashAndLaunchLogRecorder,
    ): ModLabEngineDiagnosticsProvider {
        val store = VirtualPackageStore().apply {
            put(
                VirtualPackageRecord(
                    packageName = "com.demo.social",
                    label = "Social Demo",
                    versionName = "9.1.0",
                    versionCode = 910L,
                    userId = 0,
                    baseApkPath = "/tmp/base.apk",
                    nativeLibDir = "/tmp/lib",
                ),
            )
        }
        val xposedLogs = XposedLogRingBuffer().apply {
            append(
                XposedLogEntry(
                    id = 1L,
                    timestampMs = 1_700_000_003_000L,
                    level = XposedLogLevel.WARN,
                    modulePackage = "com.demo.mod",
                    targetPackage = "com.demo.social",
                    userId = 0,
                    slotIndex = 0,
                    tag = "DemoMod",
                    message = "Hooked feed adapter",
                ),
            )
        }
        return ModLabEngineDiagnosticsProvider(
            slotPool = ProcessSlotPool(),
            xposedLogRingBuffer = xposedLogs,
            packageStore = store,
            crashAndLaunchRecorder = recorder,
            runtimeLogCollector = buildSampleRuntimeCollector(),
            clock = { 1_700_000_009_000L },
        )
    }

    private fun buildSampleRuntimeCollector(): RuntimeLogCollector = RuntimeLogCollector {
        RuntimeLogSnapshot(
            device = DeviceEnvironmentInfo(
                manufacturer = "Xiaomi",
                brand = "Xiaomi",
                model = "2410DPN6CC",
                device = "haotian",
                fingerprint = "Xiaomi/haotian:16/OS3.0",
                androidRelease = "16",
                sdkInt = 36,
                supportedAbis = "arm64-v8a",
            ),
            processExits = listOf(
                ProcessExitSummary(
                    timestampMs = 1_700_000_004_000L,
                    processName = "com.modlab.sandbox:p0",
                    pid = 8888,
                    reasonCode = 5,
                    reasonLabel = "CRASH_NATIVE (Native Signal)",
                    statusCode = 11,
                    description = "Native crash SIGSEGV in libdemo.so",
                    traceSnippet = "backtrace:\n  #00 pc 00001234 libdemo.so",
                ),
            ),
            crashLogcatLines = listOf(
                "12-14 21:00:01.000 8888 8888 E AndroidRuntime: FATAL EXCEPTION: main",
                "12-14 21:00:01.001 8888 8888 E AndroidRuntime: Process: com.demo.social, PID: 8888",
            ),
            logcatLines = listOf(
                "12-14 21:00:00.100 8888 8888 I ModLab:GuestBootstrapper: ok",
                "12-14 21:00:00.200 8888 8888 D Net: Authorization: Bearer super-secret-jwt-12345",
                "12-14 21:00:00.300 8888 8888 D Net: Cookie: session=secret-cookie-value",
                "12-14 21:00:00.400 8888 8888 E AndroidRuntime: SecurityException: com.demo.social mismatch",
            ),
        )
    }
}
