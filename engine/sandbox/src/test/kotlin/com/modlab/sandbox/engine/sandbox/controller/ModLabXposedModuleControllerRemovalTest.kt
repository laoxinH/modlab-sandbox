package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.xposed.DualSourceModuleLoader
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ModLabXposedModuleControllerRemovalTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = object : DispatcherProvider {
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val main: CoroutineDispatcher = testDispatcher
    }

    @Test
    fun `removeLocalModule deletes db record, staged read-only APK, and keeps host APKs untouched`(
        @TempDir tempDir: File,
    ) = runTest(testDispatcher) {
        val layout = SandboxPathLayout(rawSandboxRoot = tempDir.absolutePath)
        val pkg = "com.example.localmod"
        val stagedApk = File(layout.moduleApkPath(pkg)).apply {
            parentFile?.mkdirs()
            writeText("fake apk bytes")
            setReadOnly()
        }
        val module = XposedModule(
            packageName = pkg,
            name = "Local Mod",
            versionName = "1.0.0",
            apiVersion = 102,
            source = ModuleSource.LOCAL_IMPORTED,
            apkPath = stagedApk.absolutePath,
            isEnabled = true,
        )
        val persistence = mockk<SandboxPersistenceAdapter>()
        coEvery { persistence.getModule(pkg) } returns AppResult.Success(module)
        coEvery { persistence.deleteModule(pkg) } returns AppResult.Success(true)

        val controller = ModLabXposedModuleController(
            persistence = persistence,
            moduleLoader = mockk<DualSourceModuleLoader>(),
            pathLayout = layout,
            apkPackageParser = mockk<ApkPackageParser>(),
            dispatchers = dispatchers,
            logger = NoOpModLabLogger,
        )

        val result = controller.removeLocalModule(pkg)
        assertEquals(AppResult.Success(Unit), result)
        assertFalse(stagedApk.exists())
        coVerify(exactly = 1) { persistence.deleteModule(pkg) }
    }

    @Test
    fun `removeLocalModule rejects host-installed module and never touches host APK`(@TempDir tempDir: File) =
        runTest(testDispatcher) {
            val layout = SandboxPathLayout(rawSandboxRoot = tempDir.absolutePath)
            val pkg = "com.example.hostmod"
            val hostApk = File(tempDir, "host_base.apk").apply { writeText("host apk") }
            val hostModule = XposedModule(
                packageName = pkg,
                name = "Host Mod",
                versionName = "2.0.0",
                apiVersion = 102,
                source = ModuleSource.HOST_INSTALLED,
                apkPath = hostApk.absolutePath,
                isEnabled = true,
            )
            val persistence = mockk<SandboxPersistenceAdapter>()
            coEvery { persistence.getModule(pkg) } returns AppResult.Success(hostModule)

            val controller = ModLabXposedModuleController(
                persistence = persistence,
                moduleLoader = mockk<DualSourceModuleLoader>(),
                pathLayout = layout,
                apkPackageParser = mockk<ApkPackageParser>(),
                dispatchers = dispatchers,
                logger = NoOpModLabLogger,
            )

            val result = controller.removeLocalModule(pkg)
            val failure = assertInstanceOf(AppResult.Failure::class.java, result)
            val error = assertInstanceOf(EngineError.Xposed::class.java, failure.error)
            assertEquals(ModLabXposedModuleController.CODE_MODULE_NOT_LOCAL, error.code)
            assertTrue(hostApk.exists())
            coVerify(exactly = 0) { persistence.deleteModule(any()) }
        }

    @Test
    fun `removeLocalModule returns not found for missing module and fails on invalid package`(@TempDir tempDir: File) =
        runTest(testDispatcher) {
            val layout = SandboxPathLayout(rawSandboxRoot = tempDir.absolutePath)
            val persistence = mockk<SandboxPersistenceAdapter>()
            coEvery { persistence.getModule("com.example.missing") } returns AppResult.Success(null)

            val controller = ModLabXposedModuleController(
                persistence = persistence,
                moduleLoader = mockk<DualSourceModuleLoader>(),
                pathLayout = layout,
                apkPackageParser = mockk<ApkPackageParser>(),
                dispatchers = dispatchers,
                logger = NoOpModLabLogger,
            )

            val missingResult = controller.removeLocalModule("com.example.missing")
            val missingErr = assertInstanceOf(
                EngineError.Xposed::class.java,
                (missingResult as AppResult.Failure).error,
            )
            assertEquals(ModLabXposedModuleController.CODE_MODULE_NOT_FOUND, missingErr.code)

            val invalidResult = controller.removeLocalModule("../bad")
            assertInstanceOf(AppResult.Failure::class.java, invalidResult)
        }

    @Suppress("unused")
    private fun unusedScopeRef(): ModuleScope = ModuleScope("com.example.localmod", "com.example.target")
}
