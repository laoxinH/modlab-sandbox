package com.modlab.sandbox.engine.xposed

import android.app.AppComponentFactory
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList

class XposedRuntimeEngineTest {
    class DummySubject(private val token: String = "pong") {
        fun ping(): String = "$token:ok"
    }

    class HealthyTestModule : io.github.libxposed.api.XposedModule() {
        override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
            events.add("loaded:${param.processName}:${param.isSystemServer}")
        }

        override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
            events.add("pkgLoaded:${param.packageName}")
        }

        override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
            events.add("pkgReady:${param.packageName}:api=$apiVersion")
            val ping = DummySubject::class.java.getDeclaredMethod("ping")
            hook(ping).intercept { "hooked-pong" }
        }

        companion object {
            val events = CopyOnWriteArrayList<String>()
        }
    }

    class FailingTestModule : io.github.libxposed.api.XposedModule() {
        override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
            val ping = DummySubject::class.java.getDeclaredMethod("ping")
            hook(ping).intercept { "should-be-rolled-back" }
            error("simulated module init crash")
        }
    }

    @Suppress("UnusedPrivateProperty")
    class Api100TwoArgModule(private val base: Any, private val param: Any) : XposedModuleInterface

    private class InMemoryArtBackend : ArtHookBackend {
        val hooked = mutableSetOf<Executable>()
        var initCount = 0

        override fun isAvailable(): Boolean = true

        override fun initialize(): AppResult<Unit> {
            initCount++
            return AppResult.Success(Unit)
        }

        override fun hook(target: Executable, hookerObject: Any, callbackMethod: Method): AppResult<Executable> {
            hooked.add(target)
            return AppResult.Success(target)
        }

        override fun unhook(target: Executable): AppResult<Unit> {
            hooked.remove(target)
            return AppResult.Success(Unit)
        }

        override fun deoptimize(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun isHooked(target: Executable): Boolean = target in hooked
    }

    private fun candidate(
        pkg: String,
        entryClass: Class<*>,
        defaultScopes: List<String> = emptyList(),
        enabled: Boolean = true,
    ): DiscoveredXposedModule = DiscoveredXposedModule(
        module = XposedModule(
            packageName = pkg,
            name = pkg,
            versionName = "1.0.0",
            apiVersion = 102,
            source = ModuleSource.LOCAL_IMPORTED,
            apkPath = "/virtual/$pkg.apk",
            isEnabled = enabled,
        ),
        metadata = XposedModuleMetadata(
            minApiVersion = 102,
            targetApiVersion = 102,
            staticScope = false,
            entryClasses = listOf(entryClass.name),
            defaultScopes = defaultScopes,
        ),
    )

    @Test
    fun `returns ENG_XP_NOT_INITIALIZED if loading before initialize`() {
        val engine = XposedRuntimeEngine(backend = InMemoryArtBackend())
        val request = GuestModuleLoadRequest(
            targetPackageName = "com.guest.app",
            processName = "com.guest.app",
            targetAppInfo = mockk<ApplicationInfo>(relaxed = true),
            targetClassLoader = javaClass.classLoader!!,
            candidates = emptyList(),
            moduleAppInfoFactory = { mockk<ApplicationInfo>(relaxed = true) },
        )

        val result = engine.loadModulesForTarget(request)

        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        val error = assertInstanceOf(EngineError.Xposed::class.java, failure.error)
        assertEquals("ENG_XP_NOT_INITIALIZED", error.code)
    }

    @Test
    fun `installFrameworkHook requires initialize and records the framework target`() {
        val backend = InMemoryArtBackend()
        val engine = XposedRuntimeEngine(backend = backend)
        val target = DummySubject::class.java.getDeclaredMethod("ping")
        val hooker = object : io.github.libxposed.api.XposedInterface.Hooker {
            override fun intercept(chain: io.github.libxposed.api.XposedInterface.Chain): Any? = chain.proceed()
        }

        assertThrows<IllegalStateException> {
            engine.installFrameworkHook(target, "framework-test", hooker)
        }
        assertInstanceOf(AppResult.Success::class.java, engine.initialize())
        engine.installFrameworkHook(target, "framework-test", hooker)

        assertTrue(backend.isHooked(target))
        assertEquals(1, engine.dispatcher.activeHookCount(target))
    }

    @Test
    fun `loads scoped API 102 modules isolates failing module and cleans up on unload`() {
        HealthyTestModule.events.clear()
        val backend = InMemoryArtBackend()
        val faults = mutableListOf<EngineError.Xposed>()
        val engine = XposedRuntimeEngine(
            backend = backend,
            faultListener = { err -> faults.add(err) },
            classLoaderFactory = { _, _, parent -> parent },
        )

        assertInstanceOf(AppResult.Success::class.java, engine.initialize())
        assertInstanceOf(AppResult.Success::class.java, engine.initialize())
        assertEquals(1, backend.initCount)

        val result = engine.loadModulesForTarget(buildTargetLoadRequest())
        val report = assertInstanceOf(AppResult.Success::class.java, result).data as ModuleLoadReport

        assertEquals(listOf("com.mod.healthy"), report.loadedModulePackages)
        assertEquals(1, report.failures.size)
        assertEquals("com.mod.failing", report.failures.single().modulePackage)
        assertEquals("ENG_XP_MODULE_LOAD_FAILED", report.failures.single().code)
        assertTrue(report.failedModules["com.mod.failing"].orEmpty().startsWith("ENG_XP_MODULE_LOAD_FAILED:"))
        assertEquals(1, faults.size)
        assertEquals(
            listOf(
                "loaded:com.guest.target:main:false",
                "pkgLoaded:com.guest.target",
                "pkgReady:com.guest.target:api=102",
            ),
            HealthyTestModule.events.toList(),
        )
        val pingMethod = DummySubject::class.java.getDeclaredMethod("ping")
        assertEquals(1, engine.dispatcher.activeHookCount(pingMethod))
        assertTrue(backend.isHooked(pingMethod))

        engine.unloadAll()
        assertEquals(0, engine.dispatcher.activeHookCount(pingMethod))
        assertTrue(engine.loadedModulePackages().isEmpty())
    }

    @Test
    fun `hasMatchingModules returns false without initializing backend when no enabled module matches`() {
        val backend = InMemoryArtBackend()
        val engine = XposedRuntimeEngine(backend = backend)
        val candidates = listOf(
            candidate("com.mod.disabled", HealthyTestModule::class.java, listOf("com.guest.target"), enabled = false),
            candidate("com.mod.other", HealthyTestModule::class.java, listOf("com.other.app"), enabled = true),
        )
        val explicitScopes = listOf(
            ModuleScope("com.mod.disabled", "com.guest.target", userId = 0),
            ModuleScope("com.mod.other", "com.guest.target", userId = 1),
        )

        val matches = engine.hasMatchingModules(
            candidates = candidates,
            explicitScopes = explicitScopes,
            targetPackageName = "com.guest.target",
            userId = 0,
        )

        assertFalse(matches)
        assertEquals(0, backend.initCount)
        assertFalse(engine.isInitialized())
        assertTrue(ModuleLoadReport(emptyList(), emptyList(), lazySkipped = true).lazySkipped)
        assertFalse(ModuleLoadReport(emptyList(), emptyList()).lazySkipped)
    }

    @Test
    fun `hasMatchingModules returns true for matching package and userId without initializing backend`() {
        val backend = InMemoryArtBackend()
        val engine = XposedRuntimeEngine(backend = backend)
        val candidates = listOf(
            candidate("com.mod.scoped", HealthyTestModule::class.java, defaultScopes = emptyList(), enabled = true),
        )
        val explicitScopes = listOf(
            ModuleScope("com.mod.scoped", "com.guest.target", userId = 2),
        )

        assertFalse(
            engine.hasMatchingModules(
                candidates = candidates,
                explicitScopes = explicitScopes,
                targetPackageName = "com.guest.target",
                userId = 0,
            ),
        )
        assertTrue(
            engine.hasMatchingModules(
                candidates = candidates,
                explicitScopes = explicitScopes,
                targetPackageName = "com.guest.target",
                userId = 2,
            ),
        )
        assertEquals(0, backend.initCount)
        assertFalse(engine.isInitialized())
    }

    @Test
    fun `rejects spoofed API 100 entry missing no-arg constructor with ENG_XP_UNSUPPORTED_API`() {
        val backend = InMemoryArtBackend()
        val engine = XposedRuntimeEngine(
            backend = backend,
            classLoaderFactory = { _, _, parent -> parent },
        )
        assertInstanceOf(AppResult.Success::class.java, engine.initialize())

        val request = GuestModuleLoadRequest(
            targetPackageName = "com.guest.target",
            processName = "com.guest.target",
            targetAppInfo = mockk<ApplicationInfo>(relaxed = true),
            targetClassLoader = javaClass.classLoader!!,
            candidates = listOf(
                candidate("com.mod.spoofed100", Api100TwoArgModule::class.java, listOf("com.guest.target")),
            ),
            explicitScopes = listOf(ModuleScope("com.mod.spoofed100", "com.guest.target")),
            moduleAppInfoFactory = { mockk<ApplicationInfo>(relaxed = true) },
        )

        val report = assertInstanceOf(
            AppResult.Success::class.java,
            engine.loadModulesForTarget(request),
        ).data as ModuleLoadReport

        assertTrue(report.loadedModulePackages.isEmpty())
        val failure = report.failures.single()
        assertEquals(XposedModuleMetadataParser.CODE_UNSUPPORTED_API, failure.code)
        assertTrue(failure.message.contains("API 100"))
        assertTrue(failure.message.contains("no-arg constructor"))
    }

    private fun buildTargetLoadRequest(): GuestModuleLoadRequest = GuestModuleLoadRequest(
        targetPackageName = "com.guest.target",
        processName = "com.guest.target:main",
        targetAppInfo = mockk<ApplicationInfo>(relaxed = true),
        targetClassLoader = javaClass.classLoader!!,
        candidates = listOf(
            candidate("com.mod.failing", FailingTestModule::class.java, listOf("com.guest.target")),
            candidate("com.mod.healthy", HealthyTestModule::class.java, listOf("com.guest.target")),
            candidate("com.mod.outofscope", HealthyTestModule::class.java, listOf("com.other.app")),
        ),
        explicitScopes = listOf(
            ModuleScope("com.mod.failing", "com.guest.target"),
            ModuleScope("com.mod.healthy", "com.guest.target"),
        ),
        appComponentFactory = mockk<AppComponentFactory>(relaxed = true),
        moduleAppInfoFactory = { mockk<ApplicationInfo>(relaxed = true) },
    )
}
