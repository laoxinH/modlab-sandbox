package com.modlab.sandbox.engine.xposed

import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import de.robv.android.xposed.IXposedHookInitPackageResources
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_InitPackageResources
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class LegacyXposedRuntimeTest {
    abstract class AbstractSubject(private val tag: String = "concrete") {
        abstract fun abstractOp(): String

        fun concreteOp(): String = tag
    }

    class Subject(var label: String = "orig") {
        private var count: Int = 7

        fun greet(name: String): String = "$label:$name:$count"

        fun explode(): String = throw IllegalStateException("origin-boom")

        companion object {
            @JvmStatic
            private var staticFlag: Boolean = false

            @JvmStatic
            fun multiply(a: Int, b: Int): Int = a * b
        }
    }

    class ZygoteOnlyLegacyMod : IXposedHookZygoteInit {
        override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
            events.add("zygote:${startupParam.modulePath}")
            XposedBridge.hookLoadPackage(
                object : XC_LoadPackage() {
                    override fun handleLoadPackage(lpparam: LoadPackageParam) {
                        events.add("zygote-lpp:${lpparam.packageName}")
                    }
                },
            )
            XposedBridge.hookInitPackageResources(
                object : XC_InitPackageResources() {
                    override fun handleInitPackageResources(resparam: InitPackageResourcesParam) {
                        events.add("zygote-res:${resparam.packageName}")
                    }
                },
            )
        }

        companion object {
            val events = CopyOnWriteArrayList<String>()
        }
    }

    class LoadPackageLegacyMod :
        IXposedHookLoadPackage,
        IXposedHookInitPackageResources {
        override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
            events.add("lpp:${lpparam.packageName}")
            val method = XposedHelpers.findMethodExact(Subject::class.java, "greet", String::class.java)
            XposedBridge.hookMethod(method, XC_MethodReplacement.returnConstant("legacy-replaced"))
        }

        override fun handleInitPackageResources(resparam: XC_InitPackageResources.InitPackageResourcesParam) {
            events.add("res:${resparam.packageName}:${resparam.res != null}")
            resparam.res.setReplacement("com.demo", "string", "title", "ignored")
        }

        companion object {
            val events = CopyOnWriteArrayList<String>()
        }
    }

    private class FakeBackend : ArtHookBackend {
        val hookedSlots = ConcurrentHashMap<Executable, Pair<Any, Method>>()
        var initCount = 0

        override fun isAvailable(): Boolean = true

        override fun initialize(): AppResult<Unit> {
            initCount++
            return AppResult.Success(Unit)
        }

        override fun hook(target: Executable, hookerObject: Any, callbackMethod: Method): AppResult<Executable> {
            hookedSlots[target] = hookerObject to callbackMethod
            return AppResult.Success(target)
        }

        override fun unhook(target: Executable): AppResult<Unit> {
            hookedSlots.remove(target)
            return AppResult.Success(Unit)
        }

        override fun deoptimize(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun isHooked(target: Executable): Boolean = hookedSlots.containsKey(target)

        fun simulateCall(target: Executable, thisObj: Any?, vararg args: Any?): Any? {
            val (hookerObj, callback) = requireNotNull(hookedSlots[target]) { "Target not hooked" }
            val isStatic = target is Method && Modifier.isStatic(target.modifiers)
            val rawArgs: Array<Any?> = if (isStatic) {
                Array(args.size) { index -> args[index] }
            } else {
                Array(args.size + 1) { index -> if (index == 0) thisObj else args[index - 1] }
            }
            callback.isAccessible = true
            return try {
                callback.invoke(hookerObj, rawArgs)
            } catch (ex: java.lang.reflect.InvocationTargetException) {
                throw ex.targetException ?: ex
            }
        }
    }

    private lateinit var backend: FakeBackend
    private lateinit var dispatcher: XposedChainDispatcher
    private val logs = CopyOnWriteArrayList<String>()

    @BeforeEach
    fun setUp() {
        LegacyXposedRuntime.detachAll()
        ZygoteOnlyLegacyMod.events.clear()
        LoadPackageLegacyMod.events.clear()
        logs.clear()
        backend = FakeBackend()
        dispatcher = XposedChainDispatcher(backend)
        LegacyXposedRuntime.bind(
            dispatcher = dispatcher,
            logSink = ModuleAwareXposedLogSink { pkg, _, tag, msg, _ -> logs.add("$pkg:$tag:$msg") },
        )
    }

    @AfterEach
    fun tearDown() {
        LegacyXposedRuntime.detachAll()
    }

    @Test
    fun `supports before arg mutation, after result rewrite, returnEarly, and exception recovery`() {
        val greet = Subject::class.java.getDeclaredMethod("greet", String::class.java)
        val unhook = LegacyXposedRuntime.runInModuleContext("com.legacy.a") {
            XposedBridge.hookMethod(
                greet,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.args[0] = "${param.args[0]}-edited"
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        param.result = "${param.result}|after"
                    }
                },
            )
        }
        assertNotNull(unhook)
        assertEquals("orig:world-edited:7|after", backend.simulateCall(greet, Subject(), "world"))
        unhook!!.unhook()

        // Early return skips original method body while still running afterHookedMethod.
        val earlyUnhook = LegacyXposedRuntime.runInModuleContext("com.legacy.early") {
            XposedBridge.hookMethod(
                greet,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = "short"
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        param.result = "${param.result}+after"
                    }
                },
            )
        }
        assertEquals("short+after", backend.simulateCall(greet, Subject(), "ignored"))
        earlyUnhook!!.unhook()

        // Throwing inside beforeHookedMethod resets param and still calls original;
        // throwing inside afterHookedMethod restores previous result.
        val faultyUnhook = LegacyXposedRuntime.runInModuleContext("com.legacy.faulty") {
            XposedBridge.hookMethod(
                greet,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = "must-be-cleared"
                        error("before-crash")
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        error("after-crash")
                    }
                },
            )
        }
        assertEquals("orig:clean:7", backend.simulateCall(greet, Subject(), "clean"))
        assertTrue(logs.any { it.contains("before-crash") })
        assertTrue(logs.any { it.contains("after-crash") })
        faultyUnhook!!.unhook()
    }

    @Test
    fun `propagates original throwable and afterHookedMethod setThrowable without bogus error logging`() {
        val explode = Subject::class.java.getDeclaredMethod("explode")
        val passUnhook = LegacyXposedRuntime.runInModuleContext("com.legacy.throw") {
            XposedBridge.hookMethod(explode, object : XC_MethodHook() {})
        }
        val orig = assertThrows(IllegalStateException::class.java) {
            backend.simulateCall(explode, Subject())
        }
        assertEquals("origin-boom", orig.message)
        assertTrue(logs.isEmpty())
        passUnhook!!.unhook()

        val greet = Subject::class.java.getDeclaredMethod("greet", String::class.java)
        val rewriteUnhook = LegacyXposedRuntime.runInModuleContext("com.legacy.throw") {
            XposedBridge.hookMethod(
                greet,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        param.throwable = IllegalArgumentException("custom-after-throw")
                    }
                },
            )
        }
        val custom = assertThrows(IllegalArgumentException::class.java) {
            backend.simulateCall(greet, Subject(), "ok")
        }
        assertEquals("custom-after-throw", custom.message)
        assertTrue(logs.isEmpty())
        rewriteUnhook!!.unhook()
    }

    @Test
    fun `respects XposedInternalBypass, rejects Method invoke and inner classes, and filters null unhooks`() {
        val greet = Subject::class.java.getDeclaredMethod("greet", String::class.java)
        var calls = 0
        LegacyXposedRuntime.runInModuleContext("com.legacy.bypass") {
            XposedBridge.hookMethod(
                greet,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        calls++
                        val bypassed = XposedInternalBypass.runBypassed {
                            backend.simulateCall(greet, param.thisObject, "inner") as String
                        }
                        param.result = "outer:$bypassed"
                    }
                },
            )
        }
        assertEquals("outer:orig:inner:7", backend.simulateCall(greet, Subject(), "arg"))
        assertEquals(1, calls)

        val invokeMethod = Method::class.java.getDeclaredMethod("invoke", Any::class.java, Array<Any?>::class.java)
        assertThrows(IllegalArgumentException::class.java) {
            XposedBridge.hookMethod(invokeMethod, XC_MethodReplacement.DO_NOTHING)
        }
        val bridgeLog = XposedBridge::class.java.getDeclaredMethod("log", String::class.java)
        assertThrows(IllegalArgumentException::class.java) {
            XposedBridge.hookMethod(bridgeLog, XC_MethodReplacement.DO_NOTHING)
        }

        // Abstract method returns null from hookMethod and must be filtered out of hookAllMethods.
        val abstractHooks = XposedBridge.hookAllMethods(
            AbstractSubject::class.java,
            "abstractOp",
            XC_MethodReplacement.DO_NOTHING,
        )
        assertTrue(abstractHooks.isEmpty())
        val concreteHooks = XposedBridge.hookAllMethods(
            AbstractSubject::class.java,
            "concreteOp",
            XC_MethodReplacement.returnConstant("ok"),
        )
        assertEquals(1, concreteHooks.size)
        assertTrue(concreteHooks.none { it == null })
    }

    @Test
    fun `dispatches pure zygote callbacks once without multi-module duplication and cleans up on unload`() {
        val engine = XposedRuntimeEngine(
            backend = backend,
            classLoaderFactory = { _, _, parent -> parent },
        )
        assertInstanceOf(AppResult.Success::class.java, engine.initialize())

        val modZygote = legacyCandidate("com.legacy.zygote", ZygoteOnlyLegacyMod::class.java)
        val modLpp = legacyCandidate("com.legacy.lpp", LoadPackageLegacyMod::class.java)
        val request = GuestModuleLoadRequest(
            targetPackageName = "com.guest.app",
            processName = "com.guest.app",
            targetAppInfo = mockk<ApplicationInfo>(relaxed = true),
            targetClassLoader = javaClass.classLoader!!,
            candidates = listOf(modZygote, modLpp),
            explicitScopes = listOf(
                ModuleScope("com.legacy.zygote", "com.guest.app"),
                ModuleScope("com.legacy.lpp", "com.guest.app"),
            ),
            moduleAppInfoFactory = { mockk<ApplicationInfo>(relaxed = true) },
        )

        val report = (engine.loadModulesForTarget(request) as AppResult.Success).data
        assertEquals(listOf("com.legacy.zygote", "com.legacy.lpp"), report.loadedModulePackages)
        assertTrue(report.failures.isEmpty())

        // Pure ZygoteInit module's registered XC_LoadPackage & XC_InitPackageResources MUST fire
        // exactly ONCE even when a second legacy module loads afterwards.
        assertEquals(
            listOf(
                "zygote:/virtual/com.legacy.zygote.apk",
                "zygote-lpp:com.guest.app",
                "zygote-res:com.guest.app",
            ),
            ZygoteOnlyLegacyMod.events.toList(),
        )
        assertEquals(listOf("lpp:com.guest.app", "res:com.guest.app:true"), LoadPackageLegacyMod.events.toList())
        assertEquals(1, LegacyXposedRuntime.callbackRegistry.loadPackageCallbacksFor("com.legacy.zygote").size)

        val greet = Subject::class.java.getDeclaredMethod("greet", String::class.java)
        assertEquals("legacy-replaced", backend.simulateCall(greet, Subject(), "hi"))

        engine.unloadModule("com.legacy.zygote")
        assertTrue(LegacyXposedRuntime.callbackRegistry.loadPackageCallbacksFor("com.legacy.zygote").isEmpty())
        assertTrue(LegacyXposedRuntime.callbackRegistry.resourceCallbacksFor("com.legacy.zygote").isEmpty())
        assertEquals(1, engine.dispatcher.activeHookCount(greet))

        engine.unloadModule("com.legacy.lpp")
        assertEquals(0, engine.dispatcher.activeHookCount(greet))
        assertTrue(engine.loadedModulePackages().isEmpty())
    }

    @Test
    fun `XposedHelpers preserves field, invocation, additional field, and method depth semantics`() {
        val instance = XposedHelpers.newInstance(Subject::class.java, "ctor") as Subject
        assertEquals("ctor", XposedHelpers.getObjectField(instance, "label"))
        XposedHelpers.setIntField(instance, "count", 42)
        assertEquals(42, XposedHelpers.getIntField(instance, "count"))
        assertEquals("ctor:x:42", XposedHelpers.callMethod(instance, "greet", "x"))

        XposedHelpers.setStaticBooleanField(Subject::class.java, "staticFlag", true)
        assertTrue(XposedHelpers.getStaticBooleanField(Subject::class.java, "staticFlag"))
        assertEquals(21, XposedHelpers.callStaticMethod(Subject::class.java, "multiply", 3, 7))

        assertNull(XposedHelpers.setAdditionalInstanceField(instance, "k", "v1"))
        assertEquals("v1", XposedHelpers.getAdditionalInstanceField(instance, "k"))
        assertEquals("v1", XposedHelpers.removeAdditionalInstanceField(instance, "k"))
        assertNull(XposedHelpers.getAdditionalInstanceField(instance, "k"))

        assertEquals(1, XposedHelpers.incrementMethodDepth("m"))
        assertEquals(1, XposedHelpers.getMethodDepth("m"))
        assertEquals(0, XposedHelpers.decrementMethodDepth("m"))
    }

    @Test
    fun `lazy skip stays active when neither modern nor legacy module matches target`() {
        val freshBackend = FakeBackend()
        val engine = XposedRuntimeEngine(backend = freshBackend)
        val legacy = legacyCandidate("com.legacy.unscoped", LoadPackageLegacyMod::class.java)

        assertFalse(
            engine.hasMatchingModules(
                candidates = listOf(legacy),
                explicitScopes = emptyList(),
                targetPackageName = "com.guest.unmatched",
            ),
        )
        assertEquals(0, freshBackend.initCount)
        assertFalse(engine.isInitialized())
    }

    private fun legacyCandidate(pkg: String, entryClass: Class<*>): DiscoveredXposedModule = DiscoveredXposedModule(
        module = XposedModule(
            packageName = pkg,
            name = pkg,
            versionName = "1.0.0",
            apiVersion = 93,
            source = ModuleSource.HOST_INSTALLED,
            apkPath = "/virtual/$pkg.apk",
            isEnabled = true,
        ),
        metadata = XposedModuleMetadata(
            minApiVersion = 82,
            targetApiVersion = 93,
            staticScope = false,
            entryClasses = listOf(entryClass.name),
            defaultScopes = emptyList(),
            isLegacy = true,
        ),
    )
}
