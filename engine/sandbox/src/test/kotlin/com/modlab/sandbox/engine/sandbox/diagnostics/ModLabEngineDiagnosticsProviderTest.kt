package com.modlab.sandbox.engine.sandbox.diagnostics

import app.cash.turbine.test
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.bootstrap.NativeIoEngineClient
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModLabEngineDiagnosticsProviderTest {
    private val json = Json { ignoreUnknownKeys = false }

    @Test
    fun `emits live EngineHealthSnapshot updates across telemetry and slot pool changes`() = runTest {
        val slotPool = ProcessSlotPool()
        val ioStatus = NativeIoStatus(
            libraryLoaded = true,
            initialized = false,
            interceptionEnabled = false,
            backendName = "BYTEHOOK",
            activeHookCount = 0,
            ruleCount = 0,
        )
        val provider = ModLabEngineDiagnosticsProvider(
            slotPool = slotPool,
            nativeIoClient = fakeIoClient(ioStatus),
            pageAlignmentProbe = {
                PageAlignmentProbeResult(
                    systemPageSizeBytes = 16_384L,
                    is16KbAligned = true,
                    checkedLibraryCount = 2,
                    unalignedLibraries = emptyList(),
                )
            },
            clock = { 1_700_000_000_000L },
        )

        provider.health.test {
            val initial = awaitItem()
            assertFalse(initial.isHiddenApiExempted)
            assertFalse(initial.isNativeIoReady)
            assertFalse(initial.isXposedReady)
            assertTrue(initial.isPageSize16KbAligned)
            assertEquals(0, initial.activeBinderProxyCount)
            assertEquals(0, initial.activeSlotCount)

            provider.onHiddenApiExempted(true)
            assertTrue(awaitItem().isHiddenApiExempted)

            provider.onNativeIoUpdated(
                ioStatus.copy(initialized = true, interceptionEnabled = true, activeHookCount = 20),
            )
            assertTrue(awaitItem().isNativeIoReady)

            provider.onBinderProxiesInstalled(sampleBinderReport(installed = 14, degraded = 1))
            assertEquals(15, awaitItem().activeBinderProxyCount)

            provider.onXposedReady(true, ModuleLoadReport(listOf("com.mod.alpha"), emptyList()))
            assertTrue(awaitItem().isXposedReady)

            slotPool.acquireSlot("com.example.guest")
            assertEquals(1, awaitItem().activeSlotCount)

            slotPool.releaseSlot(0)
            assertEquals(0, awaitItem().activeSlotCount)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `exportDiagnosticJson produces structured valid JSON with all engine diagnostics`() = runTest {
        val slotPool = ProcessSlotPool()
        slotPool.acquireSlot("com.example.active")
        slotPool.markRunning(slotIndex = 0, pid = 8842)

        val provider = ModLabEngineDiagnosticsProvider(
            slotPool = slotPool,
            nativeIoClient = fakeIoClient(
                NativeIoStatus(
                    libraryLoaded = true,
                    initialized = true,
                    interceptionEnabled = true,
                    backendName = "BYTEHOOK",
                    activeHookCount = 22,
                    ruleCount = 9,
                ),
            ),
            pageAlignmentProbe = {
                PageAlignmentProbeResult(
                    systemPageSizeBytes = 16_384L,
                    is16KbAligned = true,
                    checkedLibraryCount = 3,
                    unalignedLibraries = emptyList(),
                )
            },
            clock = { 1_777_000_000_000L },
        )
        provider.onHiddenApiExempted(true)
        provider.onBinderProxiesInstalled(sampleBinderReport(installed = 15, degraded = 0))
        provider.onXposedReady(true, ModuleLoadReport(listOf("com.mod.one", "com.mod.two"), emptyList()))

        val exportResult = provider.exportDiagnosticJson()
        val rawJson = assertInstanceOf(AppResult.Success::class.java, exportResult).data as String
        val decoded = json.decodeFromString<SandboxDiagnosticReportDto>(rawJson)

        assertEquals(ModLabEngineDiagnosticsProvider.SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals(1_777_000_000_000L, decoded.generatedAtMs)
        assertTrue(decoded.isHiddenApiExempted)
        assertTrue(decoded.pageAlignment.is16KbAligned)
        assertEquals(16_384L, decoded.pageAlignment.systemPageSizeBytes)
        assertEquals("BYTEHOOK", decoded.nativeIo.backendName)
        assertEquals(22, decoded.nativeIo.activeHookCount)
        assertTrue(decoded.xposed.isReady)
        assertEquals(listOf("com.mod.one", "com.mod.two"), decoded.xposed.loadedModules)
        assertEquals(15, decoded.binder.installedCount)
        assertEquals(16, decoded.slotCapacity)
        assertEquals(1, decoded.activeSlotCount)
        assertEquals("com.example.active", decoded.activeSlots.single().packageName)
        assertEquals(8842, decoded.activeSlots.single().pid)
    }

    @Test
    fun `reports LSPLT backend and xposedLazySkipped in health snapshot and exported JSON`() = runTest {
        val slotPool = ProcessSlotPool()
        val provider = ModLabEngineDiagnosticsProvider(
            slotPool = slotPool,
            nativeIoClient = fakeIoClient(
                NativeIoStatus(
                    libraryLoaded = true,
                    initialized = true,
                    interceptionEnabled = true,
                    backendName = "LSPLT",
                    activeHookCount = 33,
                    ruleCount = 12,
                ),
            ),
            clock = { 1_777_000_000_123L },
        )

        provider.onHiddenApiExempted(true)
        provider.onXposedReady(
            ready = false,
            report = ModuleLoadReport(
                loadedModulePackages = emptyList(),
                failures = emptyList(),
                lazySkipped = true,
            ),
        )

        val snapshot = provider.health.value
        assertEquals("LSPLT", snapshot.nativeIoBackend)
        assertTrue(snapshot.xposedLazySkipped)
        assertFalse(snapshot.isXposedReady)

        val rawJson = assertInstanceOf(AppResult.Success::class.java, provider.exportDiagnosticJson()).data as String
        val decoded = json.decodeFromString<SandboxDiagnosticReportDto>(rawJson)
        assertEquals("LSPLT", decoded.nativeIoBackend)
        assertEquals("LSPLT", decoded.nativeIo.backendName)
        assertTrue(decoded.xposedLazySkipped)
        assertTrue(decoded.xposed.lazySkipped)
    }

    @Test
    fun `exposes live xposedLogs stream, clears logs, and includes tail summary in diagnostic JSON`() = runTest {
        val ringBuffer = XposedLogRingBuffer(capacity = 10)
        val provider = ModLabEngineDiagnosticsProvider(
            slotPool = ProcessSlotPool(),
            xposedLogRingBuffer = ringBuffer,
            clock = { 1_777_000_000_999L },
        )

        provider.recordXposedLogs(
            listOf(
                XposedLogEntry(
                    id = 0L,
                    timestampMs = 1_777_000_000_100L,
                    level = XposedLogLevel.INFO,
                    modulePackage = "com.modlab.sample.xposedmodule",
                    targetPackage = "com.modlab.sample.guest",
                    userId = 0,
                    slotIndex = 0,
                    tag = "ModLabXposedDemo",
                    message = "Hooked GuestProbe.getStatusBanner -> HOOKED_BY_MODLAB_LSPLANT_102",
                ),
            ),
        )
        assertEquals(1, provider.xposedLogs.value.size)

        val rawJson = assertInstanceOf(AppResult.Success::class.java, provider.exportDiagnosticJson()).data as String
        val decoded = json.decodeFromString<SandboxDiagnosticReportDto>(rawJson)
        assertEquals(1, decoded.xposedLogCount)
        assertEquals(1, decoded.recentXposedLogs.size)
        assertEquals("com.modlab.sample.xposedmodule", decoded.recentXposedLogs.single().modulePackage)

        provider.clearXposedLogs()
        assertTrue(provider.xposedLogs.value.isEmpty())
    }

    @Test
    fun `AndroidPageAlignmentProbe falls back to APK ZIP when nativeLibraryDir is empty on 4KB kernel`(
        @TempDir tempDir: File,
    ) {
        val emptyLibDir = File(tempDir, "empty_lib").apply { mkdirs() }
        val alignedApk = File(tempDir, "host-aligned.apk")
        createApkZip(
            alignedApk,
            mapOf(
                "lib/arm64-v8a/libmodlab_io.so" to buildArm64Elf(16_384L),
                "lib/arm64-v8a/libmodlab_xposed.so" to buildArm64Elf(16_384L),
            ),
        )
        val okProbe = AndroidPageAlignmentProbe(
            nativeLibDirsProvider = { listOf(emptyLibDir) },
            apkFilesProvider = { listOf(alignedApk) },
            pageSizeProvider = { 4_096L },
        )
        val okResult = okProbe.inspect()
        assertEquals(4_096L, okResult.systemPageSizeBytes)
        assertTrue(okResult.is16KbAligned)
        assertEquals(2, okResult.checkedLibraryCount)
        assertTrue(okResult.unalignedLibraries.isEmpty())

        val unalignedApk = File(tempDir, "host-4k.apk")
        createApkZip(
            unalignedApk,
            mapOf(
                "lib/arm64-v8a/libmodlab_io.so" to buildArm64Elf(16_384L),
                "lib/arm64-v8a/lib4k.so" to buildArm64Elf(4_096L),
            ),
        )
        val badProbe = AndroidPageAlignmentProbe(
            nativeLibDirsProvider = { listOf(emptyLibDir) },
            apkFilesProvider = { listOf(unalignedApk) },
            pageSizeProvider = { 4_096L },
        )
        val badResult = badProbe.inspect()
        assertEquals(4_096L, badResult.systemPageSizeBytes)
        assertFalse(badResult.is16KbAligned)
        assertEquals(2, badResult.checkedLibraryCount)
        assertEquals(listOf("lib4k.so"), badResult.unalignedLibraries)
    }

    private fun createApkZip(dest: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(dest.outputStream()).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    private fun buildArm64Elf(pageAlign: Long): ByteArray {
        val buf = ByteBuffer.allocate(64 + 56).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, 0x7F)
        buf.put(1, 'E'.code.toByte())
        buf.put(2, 'L'.code.toByte())
        buf.put(3, 'F'.code.toByte())
        buf.put(4, 2)
        buf.put(5, 1)
        buf.putShort(18, 183)
        buf.putLong(32, 64L)
        buf.putShort(54, 56)
        buf.putShort(56, 1)
        buf.putInt(64, 1)
        buf.putLong(64 + 48, pageAlign)
        return buf.array()
    }

    private fun fakeIoClient(status: NativeIoStatus): NativeIoEngineClient = object : NativeIoEngineClient {
        override fun initialize(debug: Boolean): AppResult<Unit> = AppResult.Success(Unit)

        override fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> = AppResult.Success(Unit)

        override fun enableInterception(): AppResult<Unit> = AppResult.Success(Unit)

        override fun status(): NativeIoStatus = status
    }

    private fun sampleBinderReport(installed: Int, degraded: Int): BinderInstallReport = BinderInstallReport(
        results = emptyMap(),
        healthSnapshot = BinderHealthSnapshot(
            totalCount = installed + degraded,
            installedCount = installed,
            degradedCount = degraded,
            failedCount = 0,
            totalInvocations = 42L,
            totalErrors = 0L,
            services = emptyList(),
        ),
    )
}
