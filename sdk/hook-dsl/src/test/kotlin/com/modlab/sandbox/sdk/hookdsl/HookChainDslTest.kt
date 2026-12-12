package com.modlab.sandbox.sdk.hookdsl

import io.github.libxposed.api.XposedInterface
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.lang.reflect.Executable

class HookChainDslTest {
    private class SampleService {
        fun greet(name: String, count: Int): String = "$name#$count"
    }

    private class FakeChain(
        private val target: Executable,
        private val receiver: Any?,
        private val initialArgs: Array<Any?>,
        private val onProceed: (Any?, Array<Any?>) -> Any?,
    ) : XposedInterface.Chain {
        var proceedCount = 0
            private set

        override fun getExecutable(): Executable = target

        override fun getThisObject(): Any? = receiver

        override fun getArgs(): List<Any?> = initialArgs.asList()

        override fun getArg(index: Int): Any? = initialArgs[index]

        override fun proceed(): Any? {
            proceedCount++
            return onProceed(receiver, initialArgs)
        }

        override fun proceed(args: Array<Any?>): Any? {
            proceedCount++
            return onProceed(receiver, args)
        }

        override fun proceedWith(thisObject: Any): Any? {
            proceedCount++
            return onProceed(thisObject, initialArgs)
        }

        override fun proceedWith(thisObject: Any, args: Array<Any?>): Any? {
            proceedCount++
            return onProceed(thisObject, args)
        }
    }

    private fun stubXposed(target: Executable): Pair<XposedInterface, () -> XposedInterface.Hooker> {
        val xposed = mockk<XposedInterface>()
        val builder = mockk<XposedInterface.HookBuilder>()
        val handle = mockk<XposedInterface.HookHandle>()
        val hookerSlot = slot<XposedInterface.Hooker>()

        every { xposed.hook(target) } returns builder
        every { builder.setPriority(any()) } returns builder
        every { builder.setExceptionMode(any()) } returns builder
        every { builder.setId(any()) } returns builder
        every { builder.intercept(capture(hookerSlot)) } returns handle

        return xposed to { hookerSlot.captured }
    }

    @Test
    fun `hookWith configures priority exceptionMode id and runs chain block`() {
        val method = SampleService::class.java.getDeclaredMethod(
            "greet",
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        val (xposed, capturedHooker) = stubXposed(method)
        val builder = xposed.hook(method)

        xposed.hookWith(
            target = method,
            configure = {
                priority = 99
                exceptionMode = XposedInterface.ExceptionMode.PROTECTIVE
                id = "greet-hook"
            },
        ) { chain ->
            val name = chain.argAs<String>(0)
            chain.proceedWithModifiedArg(0, name.uppercase())
        }

        verify { builder.setPriority(99) }
        verify { builder.setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE) }
        verify { builder.setId("greet-hook") }

        val chain = FakeChain(method, SampleService(), arrayOf("alice", 3)) { recv, args ->
            (recv as SampleService).greet(args[0] as String, args[1] as Int)
        }
        assertEquals("ALICE#3", capturedHooker().intercept(chain))
        assertEquals(1, chain.proceedCount)
    }

    @Test
    fun `returnConstant and replaceResult short-circuit original execution`() {
        val method = SampleService::class.java.getDeclaredMethod(
            "greet",
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        val (xposed, capturedHooker) = stubXposed(method)

        xposed.returnConstant(method, "fixed-value")
        val chain = FakeChain(method, SampleService(), arrayOf("bob", 1)) { _, _ -> "never-called" }

        assertEquals("fixed-value", capturedHooker().intercept(chain))
        assertEquals(0, chain.proceedCount)

        val (xposed2, capturedHooker2) = stubXposed(method)
        xposed2.replaceResult(method) { c -> "replaced:${c.argOrNull<String>(0)}:${c.argOrNull<Int>(99)}" }
        assertEquals("replaced:bob:null", capturedHooker2().intercept(chain))
        assertEquals(0, chain.proceedCount)
    }

    @Test
    fun `beforeCall afterCall and onCallError work over API 102 Chain`() {
        val method = SampleService::class.java.getDeclaredMethod(
            "greet",
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        val (xposedBefore, hookerBefore) = stubXposed(method)
        xposedBefore.beforeCall(method) { chain ->
            arrayOf("${chain.argAs<String>(0)}-pre", chain.argAs<Int>(1) + 1)
        }
        val beforeChain = FakeChain(method, SampleService(), arrayOf("neo", 4)) { recv, args ->
            (recv as SampleService).greet(args[0] as String, args[1] as Int)
        }
        assertEquals("neo-pre#5", hookerBefore().intercept(beforeChain))

        val (xposedAfter, hookerAfter) = stubXposed(method)
        xposedAfter.afterCall<String>(method) { _, res -> "$res-post" }
        val afterChain = FakeChain(method, SampleService(), arrayOf("neo", 4)) { _, _ -> "base" }
        assertEquals("base-post", hookerAfter().intercept(afterChain))

        val (xposedErr, hookerErr) = stubXposed(method)
        xposedErr.onCallError(method) { _, err -> "recovered:${err.message}" }
        val errChain = FakeChain(method, null, emptyArray()) { _, _ -> error("boom") }
        assertEquals("recovered:boom", hookerErr().intercept(errChain))
        assertNull(errChain.thisOrNull<SampleService>())
    }
}
