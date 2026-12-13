package com.modlab.sandbox.engine.xposed

import android.content.pm.ApplicationInfo
import android.util.Log
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.lang.reflect.Executable
import java.lang.reflect.Method

class XposedLogSinkTest {
    private data class RecordedModuleLog(
        val modulePackage: String,
        val priority: Int,
        val tag: String,
        val message: String,
        val throwable: Throwable?,
    )

    private data class RecordedLegacyLog(
        val priority: Int,
        val tag: String?,
        val message: String,
        val throwable: Throwable?,
    )

    class LoggingTestModule : io.github.libxposed.api.XposedModule() {
        override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
            log(Log.INFO, "DemoTag", "ready:${param.packageName}")
            log(Log.ERROR, null, "boom:${param.packageName}", TEST_THROWABLE)
        }

        companion object {
            val TEST_THROWABLE = IllegalStateException("module-log-error")
        }
    }

    class CrashingTestModule : io.github.libxposed.api.XposedModule() {
        override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
            error("simulated-runtime-fault")
        }
    }

    private class StubArtBackend : ArtHookBackend {
        override fun isAvailable(): Boolean = true

        override fun initialize(): AppResult<Unit> = AppResult.Success(Unit)

        override fun hook(target: Executable, hookerObject: Any, callbackMethod: Method): AppResult<Executable> =
            AppResult.Success(target)

        override fun unhook(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun deoptimize(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun isHooked(target: Executable): Boolean = false
    }

    @Test
    fun `ModLabXposedInterface forwards modulePackage priority tag message and throwable`() {
        val backend = StubArtBackend()
        val dispatcher = XposedChainDispatcher(backend)
        val captured = mutableListOf<RecordedModuleLog>()
        val xposed = ModLabXposedInterface(
            modulePackage = "com.example.mod.alpha",
            moduleAppInfo = mockk<ApplicationInfo>(relaxed = true),
            dispatcher = dispatcher,
            backend = backend,
            moduleLogSink = ModuleAwareXposedLogSink { modulePkg, priority, tag, message, throwable ->
                captured.add(RecordedModuleLog(modulePkg, priority, tag, message, throwable))
            },
        )
        val cause = IllegalArgumentException("bad-arg")

        xposed.log(Log.DEBUG, "AlphaTag", "hello")
        xposed.log(Log.WARN, null, "fallback-tag", cause)

        assertEquals(2, captured.size)
        assertEquals("com.example.mod.alpha", captured[0].modulePackage)
        assertEquals(Log.DEBUG, captured[0].priority)
        assertEquals("AlphaTag", captured[0].tag)
        assertEquals("hello", captured[0].message)
        assertNull(captured[0].throwable)

        assertEquals("com.example.mod.alpha", captured[1].modulePackage)
        assertEquals(Log.WARN, captured[1].priority)
        assertEquals("com.example.mod.alpha", captured[1].tag)
        assertEquals("fallback-tag", captured[1].message)
        assertSame(cause, captured[1].throwable)
    }

    @Test
    fun `ModLabXposedInterface keeps backward compatibility with legacy 4-arg XposedLogSink`() {
        val backend = StubArtBackend()
        val dispatcher = XposedChainDispatcher(backend)
        val legacyLogs = mutableListOf<RecordedLegacyLog>()
        val xposed = ModLabXposedInterface(
            modulePackage = "com.example.mod.legacy",
            moduleAppInfo = mockk<ApplicationInfo>(relaxed = true),
            dispatcher = dispatcher,
            backend = backend,
            logSink = XposedLogSink { priority, tag, message, throwable ->
                legacyLogs.add(RecordedLegacyLog(priority, tag, message, throwable))
            },
        )
        val error = RuntimeException("legacy-err")

        xposed.log(Log.INFO, "LegacyTag", "msg-1")
        xposed.log(Log.ERROR, null, "msg-2", error)

        assertEquals(2, legacyLogs.size)
        assertEquals(RecordedLegacyLog(Log.INFO, "LegacyTag", "msg-1", null), legacyLogs[0])
        assertEquals(RecordedLegacyLog(Log.ERROR, "com.example.mod.legacy", "msg-2", error), legacyLogs[1])
    }

    @Test
    fun `XposedRuntimeEngine propagates modulePackage to moduleLogSink and legacy logSink`() {
        val moduleLogs = mutableListOf<RecordedModuleLog>()
        val legacyLogs = mutableListOf<RecordedLegacyLog>()
        val engine = XposedRuntimeEngine(
            backend = StubArtBackend(),
            logSink = { priority, tag, message, throwable ->
                legacyLogs.add(RecordedLegacyLog(priority, tag, message, throwable))
            },
            classLoaderFactory = { _, _, parent -> parent },
            moduleLogSink = { modulePkg, priority, tag, message, throwable ->
                moduleLogs.add(RecordedModuleLog(modulePkg, priority, tag, message, throwable))
            },
        )
        assertInstanceOf(AppResult.Success::class.java, engine.initialize())

        val result = engine.loadModulesForTarget(buildRequest("com.mod.logger"))
        assertInstanceOf(AppResult.Success::class.java, result)

        assertEquals(2, moduleLogs.size)
        assertEquals(
            RecordedModuleLog("com.mod.logger", Log.INFO, "DemoTag", "ready:com.guest.app", null),
            moduleLogs[0],
        )
        assertEquals(
            RecordedModuleLog(
                modulePackage = "com.mod.logger",
                priority = Log.ERROR,
                tag = "com.mod.logger",
                message = "boom:com.guest.app",
                throwable = LoggingTestModule.TEST_THROWABLE,
            ),
            moduleLogs[1],
        )
        assertEquals(2, legacyLogs.size)
        assertEquals("DemoTag", legacyLogs[0].tag)
        assertSame(LoggingTestModule.TEST_THROWABLE, legacyLogs[1].throwable)
    }

    @Test
    fun `XposedRuntimeEngine supports attaching moduleLogSink via setModuleLogSink`() {
        val engine = XposedRuntimeEngine(
            backend = StubArtBackend(),
            classLoaderFactory = { _, _, parent -> parent },
        )
        val lateLogs = mutableListOf<RecordedModuleLog>()
        engine.setModuleLogSink { modulePkg, priority, tag, message, throwable ->
            lateLogs.add(RecordedModuleLog(modulePkg, priority, tag, message, throwable))
        }
        assertInstanceOf(AppResult.Success::class.java, engine.initialize())

        val result = engine.loadModulesForTarget(buildRequest("com.mod.dynamic"))
        assertInstanceOf(AppResult.Success::class.java, result)

        assertEquals(2, lateLogs.size)
        assertEquals("com.mod.dynamic", lateLogs[0].modulePackage)
        assertEquals("com.mod.dynamic", lateLogs[1].modulePackage)
        assertSame(LoggingTestModule.TEST_THROWABLE, lateLogs[1].throwable)
    }

    @Test
    fun `XposedRuntimeEngine forwards module faults to listener attached via setFaultListener`() {
        val ctorFaults = mutableListOf<EngineError.Xposed>()
        val lateFaults = mutableListOf<EngineError.Xposed>()
        val engine = XposedRuntimeEngine(
            backend = StubArtBackend(),
            faultListener = { ctorFaults.add(it) },
            classLoaderFactory = { _, _, parent -> parent },
        )
        engine.setFaultListener { lateFaults.add(it) }
        assertInstanceOf(AppResult.Success::class.java, engine.initialize())

        val result = engine.loadModulesForTarget(buildRequest("com.mod.crasher", CrashingTestModule::class.java))
        assertInstanceOf(AppResult.Success::class.java, result)
        assertEquals(1, ctorFaults.size)
        assertEquals(1, lateFaults.size)
        assertEquals("com.mod.crasher", lateFaults.single().modulePackage)
    }

    private fun buildRequest(
        modulePkg: String,
        entryClass: Class<*> = LoggingTestModule::class.java,
    ): GuestModuleLoadRequest {
        val candidate = DiscoveredXposedModule(
            module = XposedModule(
                packageName = modulePkg,
                name = modulePkg,
                versionName = "1.0.0",
                apiVersion = 102,
                source = ModuleSource.LOCAL_IMPORTED,
                apkPath = "/virtual/$modulePkg.apk",
                isEnabled = true,
            ),
            metadata = XposedModuleMetadata(
                minApiVersion = 102,
                targetApiVersion = 102,
                staticScope = false,
                entryClasses = listOf(entryClass.name),
                defaultScopes = listOf("com.guest.app"),
            ),
        )
        return GuestModuleLoadRequest(
            targetPackageName = "com.guest.app",
            processName = "com.guest.app",
            targetAppInfo = mockk<ApplicationInfo>(relaxed = true),
            targetClassLoader = javaClass.classLoader!!,
            candidates = listOf(candidate),
            explicitScopes = listOf(ModuleScope(modulePkg, "com.guest.app")),
            moduleAppInfoFactory = { mockk<ApplicationInfo>(relaxed = true) },
        )
    }
}
