package com.modlab.sandbox.engine.xposed

import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.content.res.XResources
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import external.org.apache.commons.lang3.ClassUtils
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

class XposedHelpersCompatTest {
    class OuterHolder {
        class InnerType {
            class DeepNested
        }
    }

    open class Level1
    open class Level2 : Level1()
    open class Level3 : Level2()
    class DeepCharSeq :
        Level3(),
        CharSequence {
        override val length: Int = 2
        override fun get(index: Int): Char = 'x'
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = "x"
        override fun toString(): String = "DeepCharSeq"
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class OverloadFixture {
        fun pickNumber(value: Int): String = "int:$value"
        fun pickNumber(value: Long): String = "long:$value"
        fun pickNumber(value: Any): String = "obj:$value"

        fun pickBoxedOrPrimitive(value: Int): String = "prim:$value"
        fun pickBoxedOrPrimitive(value: Int?): String = "boxed:$value"

        fun pickList(items: List<*>): String = "list:${items.size}"
        fun pickList(value: Any): String = "obj:$value"

        fun pickInterface(cs: CharSequence): String = "cs:$cs"
        fun pickInterface(value: Any): String = "obj:$value"

        fun pickWidenOrBox(value: Long): String = "widen:$value"
        fun pickWidenOrBox(value: Int?): String = "box:$value"

        fun acceptRunnable(r: Runnable): String = "run:${r.javaClass.name}"
        fun acceptObject(o: Any?): String = "any:$o"
    }

    class ReloadableLegacyMod : IXposedHookLoadPackage {
        override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
            val target = OverloadFixture::class.java.getDeclaredMethod("pickNumber", Int::class.javaPrimitiveType)
            XposedBridge.hookMethod(target, XC_MethodReplacement.returnConstant("reloaded"))
        }
    }

    class CallbackOnlyLegacyMod : IXposedHookZygoteInit {
        override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
            XposedBridge.hookLoadPackage(
                object : XC_LoadPackage() {
                    override fun handleLoadPackage(lpparam: LoadPackageParam) = Unit
                },
            )
        }
    }

    private class FakeBackend : ArtHookBackend {
        val hookedSlots = ConcurrentHashMap<Executable, Pair<Any, Method>>()

        override fun isAvailable(): Boolean = true
        override fun initialize(): AppResult<Unit> = AppResult.Success(Unit)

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
    }

    private lateinit var backend: FakeBackend

    @BeforeEach
    fun setUp() {
        LegacyXposedRuntime.detachAll()
        backend = FakeBackend()
        LegacyXposedRuntime.bind(XposedChainDispatcher(backend), ModuleAwareXposedLogSink.NO_OP)
    }

    @AfterEach
    fun tearDown() {
        LegacyXposedRuntime.detachAll()
    }

    @Test
    fun `resolves primitive, interface, and subclass overloads matching Commons Lang3 MemberUtils`() {
        val target = OverloadFixture()

        assertEquals("int:42", XposedHelpers.callMethod(target, "pickNumber", 42))
        assertEquals("long:42", XposedHelpers.callMethod(target, "pickNumber", 42L))
        assertEquals("list:2", XposedHelpers.callMethod(target, "pickList", arrayListOf("a", "b")))
        assertEquals("cs:DeepCharSeq", XposedHelpers.callMethod(target, "pickInterface", DeepCharSeq()))

        // Exact wrapper match beats unboxing when both exist; widening beats boxing for primitive int.class.
        val exactBoxed = XposedHelpers.findMethodBestMatch(
            OverloadFixture::class.java,
            "pickBoxedOrPrimitive",
            Int::class.javaObjectType,
        )
        assertEquals(Int::class.javaObjectType, exactBoxed.parameterTypes[0])

        val widened = XposedHelpers.findMethodBestMatch(
            OverloadFixture::class.java,
            "pickWidenOrBox",
            Int::class.javaPrimitiveType!!,
        )
        assertEquals(Long::class.javaPrimitiveType, widened.parameterTypes[0])
    }

    @Test
    fun `resolves dot-notation inner classes, arrays, null assignability, and anonymous cache keys`() {
        val cl = javaClass.classLoader!!
        val inner = XposedHelpers.findClass(
            "com.modlab.sandbox.engine.xposed.XposedHelpersCompatTest.OuterHolder.InnerType",
            cl,
        )
        val deep = XposedHelpers.findClass(
            "com.modlab.sandbox.engine.xposed.XposedHelpersCompatTest.OuterHolder.InnerType.DeepNested",
            cl,
        )
        val innerArr = XposedHelpers.findClass(
            "com.modlab.sandbox.engine.xposed.XposedHelpersCompatTest.OuterHolder.InnerType[]",
            cl,
        )
        assertEquals(OuterHolder.InnerType::class.java, inner)
        assertEquals(OuterHolder.InnerType.DeepNested::class.java, deep)
        assertEquals(Array<OuterHolder.InnerType>::class.java, innerArr)
        assertTrue(ClassUtils.isAssignable(null as Array<Class<*>>?, null, true))
        assertTrue(ClassUtils.isAssignable(null as Array<Class<*>>?, emptyArray(), true))

        // Anonymous classes have null canonicalName and must never collide with null in METHOD_CACHE.
        val anon1 = Runnable {}
        val anon2 = Runnable {}
        assertEquals(null, anon1.javaClass.canonicalName)
        val m1 = XposedHelpers.findMethodBestMatch(OverloadFixture::class.java, "acceptRunnable", anon1)
        val m2 = XposedHelpers.findMethodBestMatch(OverloadFixture::class.java, "acceptRunnable", anon2)
        val mNull = XposedHelpers.findMethodBestMatch(OverloadFixture::class.java, "acceptObject", null as Any?)
        assertEquals("acceptRunnable", m1.name)
        assertEquals("acceptRunnable", m2.name)
        assertEquals("acceptObject", mNull.name)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `findAndHookMethod preserves explicit caller ClassLoader and XResources extends Resources`() {
        val loadedNames = mutableListOf<String>()
        val trackingLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                loadedNames.add(name)
                return super.loadClass(name, resolve)
            }
        }
        // java.lang.String has a bootstrap ClassLoader, yet string parameter types MUST be resolved
        // via the caller-supplied trackingLoader rather than discarding it for clazz.getClassLoader().
        val unhook = XposedHelpers.findAndHookMethod(
            "java.lang.String",
            trackingLoader,
            "contains",
            "java.lang.CharSequence",
            object : XC_MethodHook() {},
        )
        assertNotNull(unhook)
        assertTrue("java.lang.String" in loadedNames)
        assertTrue("java.lang.CharSequence" in loadedNames)
        unhook.unhook()
        assertEquals(0, LegacyXposedRuntime.trackedHookHandleCount(LegacyXposedRuntime.DEFAULT_MODULE_PACKAGE))

        val xRes: Any = XResources("com.demo.guest")
        assertTrue(xRes is Resources)
        assertEquals("com.demo.guest", (xRes as XResources).packageName)
        assertEquals(93, XposedBridge.getXposedVersion())
        assertEquals(XposedBridge.XPOSED_BRIDGE_VERSION, XposedBridge.getXposedVersion())
    }

    @Test
    fun `reloading a legacy module preserves new hooks and detachAll clears callback-only modules`() {
        val engine = XposedRuntimeEngine(
            backend = backend,
            classLoaderFactory = { _, _, parent -> parent },
        )
        engine.initialize()

        val reloadMod = legacyCandidate("com.legacy.reload", ReloadableLegacyMod::class.java)
        val cbOnlyMod = legacyCandidate("com.legacy.cbonly", CallbackOnlyLegacyMod::class.java)
        val request = GuestModuleLoadRequest(
            targetPackageName = "com.guest.app",
            processName = "com.guest.app",
            targetAppInfo = mockk<ApplicationInfo>(relaxed = true),
            targetClassLoader = javaClass.classLoader!!,
            candidates = listOf(reloadMod, cbOnlyMod),
            explicitScopes = listOf(
                ModuleScope("com.legacy.reload", "com.guest.app"),
                ModuleScope("com.legacy.cbonly", "com.guest.app"),
            ),
            moduleAppInfoFactory = { mockk<ApplicationInfo>(relaxed = true) },
        )

        val target = OverloadFixture::class.java.getDeclaredMethod("pickNumber", Int::class.javaPrimitiveType)
        engine.loadModulesForTarget(request)
        assertEquals(1, engine.dispatcher.activeHookCount(target))
        assertEquals(1, LegacyXposedRuntime.trackedHookHandleCount("com.legacy.reload"))

        // Second load of the same module must detach old hooks BEFORE loading, keeping the new hook alive.
        engine.loadModulesForTarget(request)
        assertEquals(1, engine.dispatcher.activeHookCount(target))
        assertEquals(1, LegacyXposedRuntime.trackedHookHandleCount("com.legacy.reload"))

        // Callback-only module (0 method hooks) must be completely purged by detachAll().
        assertFalse(LegacyXposedRuntime.callbackRegistry.loadPackageCallbacksFor("com.legacy.cbonly").isEmpty())
        LegacyXposedRuntime.detachAll()
        assertTrue(LegacyXposedRuntime.callbackRegistry.loadPackageCallbacksFor("com.legacy.cbonly").isEmpty())
        assertEquals(0, engine.dispatcher.activeHookCount(target))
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
