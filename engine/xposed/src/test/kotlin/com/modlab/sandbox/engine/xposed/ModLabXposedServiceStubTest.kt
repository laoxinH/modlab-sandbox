package com.modlab.sandbox.engine.xposed

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import io.github.libxposed.service.IXposedScopeCallback
import io.github.libxposed.service.IXposedService
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ModLabXposedServiceStubTest {
    @Test
    fun `stub reports API 102 metadata and delegates scope operations`(@TempDir tempDir: File) {
        val scopes = linkedSetOf("com.target.initial")
        val backend = object : XposedServiceBackend {
            override val frameworkVersion: String = "0.5.0"
            override val frameworkVersionCode: Long = 500L

            override fun getScope(modulePackage: String): List<String> = scopes.toList()

            override fun requestScope(modulePackage: String, packages: List<String>): AppResult<List<String>> {
                scopes.addAll(packages)
                return AppResult.Success(packages)
            }

            override fun removeScope(modulePackage: String, packages: List<String>): AppResult<Unit> {
                scopes.removeAll(packages.toSet())
                return AppResult.Success(Unit)
            }
        }
        val storage = ModuleRemoteStorage(tempDir)
        val stub = ModLabXposedServiceHandler("com.example.module", storage, backend)

        assertEquals(IXposedService.API_102, stub.getApiVersion())
        assertEquals(ModLabXposedServiceStub.FRAMEWORK_NAME, stub.getFrameworkName())
        assertEquals("0.5.0", stub.getFrameworkVersion())
        assertEquals(500L, stub.getFrameworkVersionCode())
        assertEquals(IXposedService.PROP_CAP_REMOTE, stub.getFrameworkProperties())
        assertEquals(listOf("com.target.initial"), stub.getScope())

        val callback = mockk<IXposedScopeCallback>(relaxed = true)
        stub.requestScope(listOf("com.target.second"), callback)
        verify { callback.onScopeRequestApproved(listOf("com.target.second")) }
        assertTrue("com.target.second" in stub.getScope())

        stub.removeScope(listOf("com.target.initial"))
        assertEquals(listOf("com.target.second"), stub.getScope())
    }

    @Test
    fun `requestScope invokes failure callback when backend rejects`(@TempDir tempDir: File) {
        val backend = object : XposedServiceBackend {
            override val frameworkVersion: String = "0.5.0"
            override val frameworkVersionCode: Long = 500L

            override fun getScope(modulePackage: String): List<String> = emptyList()

            override fun requestScope(modulePackage: String, packages: List<String>): AppResult<List<String>> =
                AppResult.Failure(
                    EngineError.Xposed(
                        modulePackage = modulePackage,
                        code = "ENG_XP_SCOPE_DENIED",
                        message = "Scope update denied",
                    ),
                )

            override fun removeScope(modulePackage: String, packages: List<String>): AppResult<Unit> =
                AppResult.Success(Unit)
        }
        val stub = ModLabXposedServiceHandler("com.example.module", ModuleRemoteStorage(tempDir), backend)
        val callback = mockk<IXposedScopeCallback>(relaxed = true)

        stub.requestScope(listOf("com.target.denied"), callback)

        verify { callback.onScopeRequestFailed("Scope update denied") }
    }

    @Test
    fun `cross-instance ModuleRemoteStorage updates are reloaded on disk change`(@TempDir tempDir: File) {
        val hostStorage = ModuleRemoteStorage(tempDir)
        val guestStorage = ModuleRemoteStorage(tempDir)

        val guestPrefs = guestStorage.getPreferences("module_config")
        assertFalse(guestPrefs.getBoolean("feature_enabled", false))

        hostStorage.applyPreferencesUpdate(
            group = "module_config",
            clearAll = false,
            deletedKeys = emptySet(),
            putValues = mapOf("feature_enabled" to true, "mode" to "pro"),
        )

        // Ensure mtime/length differs and guest reader picks up host write transparently
        assertTrue(guestPrefs.getBoolean("feature_enabled", false))
        assertEquals("pro", guestPrefs.getString("mode", null))

        hostStorage.deletePreferences("module_config")
        assertFalse(guestPrefs.getBoolean("feature_enabled", false))
    }

    @Test
    fun `remote file deletion removes valid file and ignores traversal names`(@TempDir tempDir: File) {
        val storage = ModuleRemoteStorage(tempDir)
        val filesDir = File(tempDir, "remote_files").apply { mkdirs() }
        val target = File(filesDir, "rules.json").apply { writeText("{}") }

        assertEquals(listOf("rules.json"), storage.listFiles().toList())
        assertFalse(storage.deleteFile("../outside.txt"))
        assertTrue(storage.deleteFile("rules.json"))
        assertFalse(target.exists())
        assertTrue(storage.listFiles().isEmpty())
    }

    @Test
    fun `ModLabXposedInterface and ModLabXposedServiceHandler report consistent framework properties`(
        @TempDir tempDir: File,
    ) {
        val compatModules = setOf("com.example.compat.mod")
        val backend = object : XposedServiceBackend {
            override val frameworkVersion: String = "1.1.0"
            override val frameworkVersionCode: Long = 110L

            override fun getScope(modulePackage: String): List<String> = emptyList()

            override fun requestScope(modulePackage: String, packages: List<String>): AppResult<List<String>> =
                AppResult.Success(packages)

            override fun removeScope(modulePackage: String, packages: List<String>): AppResult<Unit> =
                AppResult.Success(Unit)

            override fun getFrameworkProperties(modulePackage: String): Long =
                ModLabXposedInterface.resolveFrameworkProperties(modulePackage in compatModules)
        }
        val storage = ModuleRemoteStorage(tempDir)
        val defaultService = ModLabXposedServiceHandler("com.example.default.mod", storage, backend)
        val compatService = ModLabXposedServiceHandler("com.example.compat.mod", storage, backend)

        val fakeDispatcher = mockk<XposedChainDispatcher>(relaxed = true)
        val fakeBackend = mockk<ArtHookBackend>(relaxed = true)
        val appInfo = mockk<android.content.pm.ApplicationInfo>(relaxed = true)
        val defaultIface = ModLabXposedInterface("com.example.default.mod", appInfo, fakeDispatcher, fakeBackend)
        val compatIface = ModLabXposedInterface(
            modulePackage = "com.example.compat.mod",
            moduleAppInfo = appInfo,
            dispatcher = fakeDispatcher,
            backend = fakeBackend,
            frameworkProperties = ModLabXposedInterface.resolveFrameworkProperties(advertiseSystemCapCompat = true),
        )

        assertEquals(IXposedService.PROP_CAP_REMOTE, defaultService.getFrameworkProperties())
        assertEquals(IXposedService.PROP_CAP_REMOTE, defaultIface.getFrameworkProperties())
        assertEquals(
            IXposedService.PROP_CAP_REMOTE or IXposedService.PROP_CAP_SYSTEM,
            compatService.getFrameworkProperties(),
        )
        assertEquals(compatService.getFrameworkProperties(), compatIface.getFrameworkProperties())
    }

    @Test
    fun `isCustomModuleProvider detects non-Xposed custom providers while skipping boilerplate`() {
        assertTrue(
            AndroidHostPackageProvider.isCustomModuleProvider(
                "com.example.mod.AdmissionProvider",
                "com.example.mod.admission",
            ),
        )
        assertFalse(
            AndroidHostPackageProvider.isCustomModuleProvider(
                AndroidHostPackageProvider.XPOSED_PROVIDER_CLASS,
                "com.example.mod.XposedService",
            ),
        )
        assertFalse(
            AndroidHostPackageProvider.isCustomModuleProvider(
                "androidx.startup.InitializationProvider",
                "com.example.mod.androidx-startup",
            ),
        )
    }
}
