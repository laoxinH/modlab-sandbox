package com.modlab.sandbox.engine.xposed

import android.app.AppComponentFactory
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class XposedTwoPhaseLifecycleTest {
    @BeforeEach
    fun resetEvents() {
        recordedEvents.clear()
    }

    @Test
    fun `two-phase dispatch invokes onPackageReady only after Application state binding`() {
        val engine = XposedRuntimeEngine(
            backend = createFakeBackend(),
            classLoaderFactory = ModuleClassLoaderFactory { _, _, _ -> RecordingEntry::class.java.classLoader!! },
        )
        assertInstanceOf(AppResult.Success::class.java, engine.initialize())

        val request = createSampleRequest()
        val step5 = engine.loadModulesForTarget(request, dispatchPackageReady = false)
        assertInstanceOf(AppResult.Success::class.java, step5)
        assertEquals(listOf("onModuleLoaded", "onPackageLoaded"), recordedEvents)

        // Step 6 binds guest Application before invoking onPackageReady, then calls Application.onCreate
        recordedEvents.add("bindApplicationState")
        val readyFailures = engine.dispatchPackageReady(request)
        assertTrue(readyFailures.isEmpty())
        recordedEvents.add("applicationOnCreate")

        assertEquals(
            listOf(
                "onModuleLoaded",
                "onPackageLoaded",
                "bindApplicationState",
                "onPackageReady",
                "applicationOnCreate",
            ),
            recordedEvents,
        )
    }

    private fun createFakeBackend(): ArtHookBackend = object : ArtHookBackend {
        override fun initialize(): AppResult<Unit> = AppResult.Success(Unit)

        override fun isAvailable(): Boolean = true

        override fun hook(
            target: java.lang.reflect.Executable,
            hookerObject: Any,
            callbackMethod: java.lang.reflect.Method,
        ): AppResult<java.lang.reflect.Executable> = error("unused")

        override fun unhook(target: java.lang.reflect.Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun isHooked(target: java.lang.reflect.Executable): Boolean = false

        override fun deoptimize(target: java.lang.reflect.Executable): AppResult<Unit> = AppResult.Success(Unit)
    }

    private fun createSampleRequest(): GuestModuleLoadRequest {
        val candidate = DiscoveredXposedModule(
            module = XposedModule(
                packageName = "com.example.mod",
                name = "Mod",
                versionName = "1.0",
                apiVersion = 102,
                source = ModuleSource.HOST_INSTALLED,
                apkPath = "/fake/mod.apk",
                isEnabled = true,
                defaultScopes = listOf("com.example.guest"),
            ),
            metadata = XposedModuleMetadata(
                minApiVersion = 102,
                targetApiVersion = 102,
                staticScope = false,
                entryClasses = listOf(RecordingEntry::class.java.name),
                defaultScopes = listOf("com.example.guest"),
            ),
        )
        return GuestModuleLoadRequest(
            targetPackageName = "com.example.guest",
            processName = "com.example.guest",
            targetAppInfo = mockk<ApplicationInfo>(relaxed = true),
            targetClassLoader = RecordingEntry::class.java.classLoader!!,
            candidates = listOf(candidate),
            explicitScopes = listOf(ModuleScope("com.example.mod", "com.example.guest", 0)),
            appComponentFactory = mockk<AppComponentFactory>(relaxed = true),
            moduleAppInfoFactory = { mockk<ApplicationInfo>(relaxed = true) },
        )
    }

    class RecordingEntry : XposedModuleInterface {
        override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
            recordedEvents.add("onModuleLoaded")
        }

        override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
            recordedEvents.add("onPackageLoaded")
        }

        override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
            recordedEvents.add("onPackageReady")
        }
    }

    companion object {
        val recordedEvents: MutableList<String> = mutableListOf()
    }
}
