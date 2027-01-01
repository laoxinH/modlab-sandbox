package com.modlab.sandbox.engine.xposed

import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.error.HookFailedError
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

class XposedChainDispatcherTest {
    private class SampleTarget(val prefix: String = "orig") {
        fun compute(label: String, value: Int): String = "$prefix:$label:$value"

        fun failing(flag: Boolean): String {
            if (flag) throw IllegalArgumentException("origin-boom")
            return "safe"
        }

        fun formatItems(tag: String, vararg items: String): String = "$tag:[${items.joinToString(",")}]"

        companion object {
            @JvmStatic
            fun staticAdd(a: Int, b: Int): Int = a + b
        }
    }

    private class FakeArtHookBackend : ArtHookBackend {
        val hookedSlots = ConcurrentHashMap<Executable, Pair<Any, Method>>()
        val hookedTargets = mutableListOf<Executable>()
        val unhookedTargets = mutableListOf<Executable>()
        val syncedBackups = mutableListOf<Pair<Executable, Executable>>()

        override fun isAvailable(): Boolean = true

        override fun initialize(): AppResult<Unit> = AppResult.Success(Unit)

        override fun hook(target: Executable, hookerObject: Any, callbackMethod: Method): AppResult<Executable> {
            hookedSlots[target] = hookerObject to callbackMethod
            hookedTargets.add(target)
            return AppResult.Success(target)
        }

        override fun unhook(target: Executable): AppResult<Unit> {
            hookedSlots.remove(target)
            unhookedTargets.add(target)
            return AppResult.Success(Unit)
        }

        override fun deoptimize(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun isHooked(target: Executable): Boolean = hookedSlots.containsKey(target)

        override fun syncBackupMetadata(backup: Executable, target: Executable) {
            syncedBackups.add(backup to target)
        }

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

    private fun newInterface(
        pkg: String,
        dispatcher: XposedChainDispatcher,
        backend: ArtHookBackend,
    ): ModLabXposedInterface = ModLabXposedInterface(
        modulePackage = pkg,
        moduleAppInfo = mockk<ApplicationInfo>(relaxed = true),
        dispatcher = dispatcher,
        backend = backend,
    )

    @Test
    fun `dispatches multiple interceptors in descending priority order with arg and result rewriting`() {
        val backend = FakeArtHookBackend()
        val dispatcher = XposedChainDispatcher(backend)
        val modA = newInterface("com.mod.a", dispatcher, backend)
        val modB = newInterface("com.mod.b", dispatcher, backend)
        val target = SampleTarget::class.java.getDeclaredMethod(
            "compute",
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        val trace = mutableListOf<String>()

        modB.hook(target).setPriority(10).intercept { chain ->
            trace.add("low-before")
            val next = chain.proceed(arrayOf(chain.getArg(0), (chain.getArg(1) as Int) + 5)) as String
            trace.add("low-after")
            "$next|low"
        }
        modA.hook(target).setPriority(100).intercept { chain ->
            trace.add("high-before")
            val next = chain.proceed(arrayOf("${chain.getArg(0)}-hi", chain.getArg(1))) as String
            trace.add("high-after")
            "$next|high"
        }

        val result = backend.simulateCall(target, SampleTarget("srv"), "req", 7)

        assertEquals("srv:req-hi:12|low|high", result)
        assertEquals(listOf("high-before", "low-before", "low-after", "high-after"), trace)
    }

    @Test
    fun `supports short-circuit return replacement and proceedWith receiver replacement`() {
        val backend = FakeArtHookBackend()
        val dispatcher = XposedChainDispatcher(backend)
        val mod = newInterface("com.mod.short", dispatcher, backend)
        val target = SampleTarget::class.java.getDeclaredMethod(
            "compute",
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        var downstreamCalled = false

        mod.hook(target).setPriority(10).intercept { chain ->
            downstreamCalled = true
            chain.proceed()
        }
        val highHandle = mod.hook(target).setPriority(90).intercept { "short-circuited" }

        assertEquals("short-circuited", backend.simulateCall(target, SampleTarget(), "x", 1))
        assertFalse(downstreamCalled)

        highHandle.replaceHook { chain ->
            chain.proceedWith(SampleTarget("alt"), arrayOf<Any?>("y", 9))
        }

        assertEquals("alt:y:9", backend.simulateCall(target, SampleTarget("orig"), "x", 1))
        assertTrue(downstreamCalled)
    }

    @Test
    fun `isolates faulty hooker in DEFAULT mode while preserving remaining chain and original exceptions`() {
        val backend = FakeArtHookBackend()
        val recordedFaults = mutableListOf<EngineError.Xposed>()
        val dispatcher = XposedChainDispatcher(backend) { error -> recordedFaults.add(error) }
        val modBad = newInterface("com.mod.bad", dispatcher, backend)
        val modGood = newInterface("com.mod.good", dispatcher, backend)
        val addMethod = SampleTarget::class.java.getDeclaredMethod(
            "staticAdd",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )

        modBad.hook(addMethod).setPriority(100).intercept {
            error("broken module before proceed")
        }
        modGood.hook(addMethod).setPriority(50).intercept { chain ->
            (chain.proceed() as Int) * 10
        }

        val result = backend.simulateCall(addMethod, null, 2, 3)

        assertEquals(50, result)
        assertEquals(1, recordedFaults.size)
        assertEquals("com.mod.bad", recordedFaults.single().modulePackage)
        assertEquals("ENG_XP_HOOKER_FAULT", recordedFaults.single().code)
    }

    @Test
    fun `propagates original method exception and PASSTHROUGH hooker exception`() {
        val backend = FakeArtHookBackend()
        val recordedFaults = mutableListOf<EngineError.Xposed>()
        val dispatcher = XposedChainDispatcher(backend) { error -> recordedFaults.add(error) }
        val mod = newInterface("com.mod.pass", dispatcher, backend)
        val failingMethod = SampleTarget::class.java.getDeclaredMethod("failing", Boolean::class.javaPrimitiveType)

        val handle = mod.hook(failingMethod).intercept { chain -> chain.proceed() }
        val originEx = assertThrows(IllegalArgumentException::class.java) {
            backend.simulateCall(failingMethod, SampleTarget(), true)
        }
        assertEquals("origin-boom", originEx.message)
        assertTrue(recordedFaults.isEmpty())

        handle.unhook()
        assertEquals(0, dispatcher.activeHookCount(failingMethod))
        assertTrue(backend.isHooked(failingMethod))
        assertTrue(backend.unhookedTargets.isEmpty())
        assertEquals("safe", backend.simulateCall(failingMethod, SampleTarget(), false))

        mod.hook(failingMethod)
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { throw IllegalStateException("intentional-pass") }

        val passEx = assertThrows(IllegalStateException::class.java) {
            backend.simulateCall(failingMethod, SampleTarget(), false)
        }
        assertEquals("intentional-pass", passEx.message)
        assertEquals(listOf(failingMethod), backend.hookedTargets)
        assertTrue(recordedFaults.isEmpty())
    }

    @Test
    fun `logically detaches interceptors on unhook without native unhook and reuses slot on rehook`() {
        val backend = FakeArtHookBackend()
        val dispatcher = XposedChainDispatcher(backend)
        val mod = newInterface("com.mod.inv", dispatcher, backend)
        val addMethod = SampleTarget::class.java.getDeclaredMethod(
            "staticAdd",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )

        val h1 = mod.hook(addMethod).setPriority(80).setId("h1").intercept { chain ->
            (chain.proceed() as Int) + 100
        }
        val h2 = mod.hook(addMethod).setPriority(20).setId("h2").intercept { chain ->
            (chain.proceed() as Int) + 10
        }

        val originValue = mod.getInvoker(addMethod)
            .setType(XposedInterface.Invoker.Type.ORIGIN)
            .invoke(null, 2, 3)
        assertEquals(5, originValue)

        val partialChainValue = mod.getInvoker(addMethod)
            .setType(XposedInterface.Invoker.Type.Chain(50))
            .invoke(null, 2, 3)
        assertEquals(15, partialChainValue)

        assertEquals("h1", h1.id)
        assertEquals(1, dispatcher.totalHookedTargets())
        h1.unhook()
        assertEquals(1, dispatcher.activeHookCount(addMethod))
        assertEquals(1, dispatcher.totalHookedTargets())
        assertTrue(backend.isHooked(addMethod))

        h2.unhook()
        // Repeated unhook must remain idempotent and never invoke native unhook.
        h2.unhook()
        assertEquals(0, dispatcher.activeHookCount(addMethod))
        assertEquals(0, dispatcher.totalHookedTargets())
        assertTrue(backend.isHooked(addMethod))
        assertTrue(backend.unhookedTargets.isEmpty())
        assertEquals(5, backend.simulateCall(addMethod, null, 2, 3))
        assertThrows(HookFailedError::class.java) {
            h2.replaceHook { chain -> chain.proceed() }
        }

        // Re-hooking the same target must reuse the retained ART slot without a second backend hook.
        mod.hook(addMethod).intercept { chain -> (chain.proceed() as Int) + 1000 }
        assertEquals(1, dispatcher.activeHookCount(addMethod))
        assertEquals(1, dispatcher.totalHookedTargets())
        assertEquals(listOf(addMethod), backend.hookedTargets)
        assertEquals(1005, backend.simulateCall(addMethod, null, 2, 3))
    }

    @Test
    fun `HookSlot and onNativeCallback remain public for LSPlant generated bridge classes`() {
        val slotClass = XposedChainDispatcher.HookSlot::class.java
        val callbackMethod = slotClass.getDeclaredMethod("onNativeCallback", Array<Any?>::class.java)
        assertTrue(Modifier.isPublic(slotClass.modifiers), "HookSlot must be public for LSPlant ModLabLspHooker_")
        assertTrue(Modifier.isPublic(callbackMethod.modifiers), "onNativeCallback must be public for LSPlant")
    }

    @Test
    fun `XposedInternalBypass skips module interceptor chain during nested loopback forwarding`() {
        val backend = FakeArtHookBackend()
        val dispatcher = XposedChainDispatcher(backend)
        val mod = newInterface("com.mod.stubhook", dispatcher, backend)
        val addMethod = SampleTarget::class.java.getDeclaredMethod(
            "staticAdd",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        var hookInvocations = 0

        mod.hook(addMethod).intercept { chain ->
            hookInvocations++
            // Simulate Stub loopback forwarding back through the same hooked Stub$Proxy method
            val forwarded = XposedInternalBypass.runBypassed {
                backend.simulateCall(addMethod, null, 2, 3) as Int
            }
            forwarded + 100
        }

        val outerResult = backend.simulateCall(addMethod, null, 2, 3)
        assertEquals(105, outerResult)
        assertEquals(1, hookInvocations, "User Xposed hook must fire once on outer call without re-entry recursion")
        assertFalse(XposedInternalBypass.isBypassed(), "Bypass guard must unwind cleanly")
    }

    @Test
    fun `syncs backup metadata once per hooked slot and preserves varargs array arguments on proceed`() {
        val backend = FakeArtHookBackend()
        val dispatcher = XposedChainDispatcher(backend)
        val mod = newInterface("com.mod.varargs", dispatcher, backend)
        val varargsMethod = SampleTarget::class.java.getDeclaredMethod(
            "formatItems",
            String::class.java,
            Array<String>::class.java,
        )

        val h1 = mod.hook(varargsMethod).intercept { chain ->
            val items = chain.getArg(1) as Array<*>
            val updated = arrayOf("first", *items.map { it.toString() }.toTypedArray())
            chain.proceed(arrayOf(chain.getArg(0), updated))
        }
        assertEquals(listOf(varargsMethod to varargsMethod), backend.syncedBackups)

        val output = backend.simulateCall(varargsMethod, SampleTarget(), "hdr", arrayOf("a", "b"))
        assertEquals("hdr:[first,a,b]", output)

        h1.unhook()
        mod.hook(varargsMethod).intercept { chain -> chain.proceed() }
        // Re-hooking retained slot must not re-run backend.hook or syncBackupMetadata.
        assertEquals(1, backend.syncedBackups.size)
        assertEquals("hdr:[x]", backend.simulateCall(varargsMethod, SampleTarget(), "hdr", arrayOf("x")))
    }
}
