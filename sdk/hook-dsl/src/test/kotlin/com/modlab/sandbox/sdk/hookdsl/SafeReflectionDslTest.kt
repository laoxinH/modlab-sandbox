package com.modlab.sandbox.sdk.hookdsl

import io.github.libxposed.api.XposedInterface
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SafeReflectionDslTest {
    private open class BaseTarget {
        @Suppress("unused")
        private fun secretBase(x: Int): Int = x * 2
    }

    private class ChildTarget(val label: String) : BaseTarget() {
        @Suppress("unused")
        private fun overloaded(a: String): String = "$label:$a"

        @Suppress("unused")
        private fun overloaded(a: String, b: Int): String = "$label:$a:$b"
    }

    @Test
    fun `finds classes methods across hierarchy and constructors safely`() {
        val loader = javaClass.classLoader!!

        val foundClass = loader.findClassOrNull(ChildTarget::class.java.name)
        assertEquals(ChildTarget::class.java, foundClass)
        assertNull(loader.findClassOrNull("com.modlab.does.NotExist"))
        assertTrue(loader.findClassResult("com.modlab.does.NotExist").isFailure)

        val inheritedMethod = ChildTarget::class.java.findMethodOrNull("secretBase", Int::class.javaPrimitiveType!!)
        assertNotNull(inheritedMethod)
        assertEquals(14, inheritedMethod!!.invoke(ChildTarget("c"), 7))

        assertNull(ChildTarget::class.java.findMethodOrNull("missingMethod"))

        val ctor = ChildTarget::class.java.findConstructorOrNull(String::class.java)
        assertNotNull(ctor)
        assertEquals("hello", ctor!!.newInstance("hello").label)
        assertNull(ChildTarget::class.java.findConstructorOrNull(Int::class.javaPrimitiveType!!))

        assertEquals(2, ChildTarget::class.java.findMethodsByName("overloaded").size)
        assertEquals(1, ChildTarget::class.java.findMethodsByName("overloaded", parameterCount = 2).size)
    }

    @Test
    fun `interceptMethod returns success when target exists and failure when missing`() {
        val xposed = mockk<XposedInterface>()
        val builder = mockk<XposedInterface.HookBuilder>()
        val handle = mockk<XposedInterface.HookHandle>()
        every { xposed.hook(any()) } returns builder
        every { builder.setPriority(any()) } returns builder
        every { builder.setExceptionMode(any()) } returns builder
        every { builder.setId(any()) } returns builder
        every { builder.intercept(any()) } returns handle

        val ok = xposed.interceptMethod(
            classLoader = javaClass.classLoader!!,
            className = ChildTarget::class.java.name,
            methodName = "secretBase",
            parameterTypes = arrayOf(Int::class.javaPrimitiveType!!),
        ) { chain -> chain.proceed() }
        assertTrue(ok.isSuccess)
        assertEquals(handle, ok.getOrNull())

        val missing = xposed.interceptMethod(
            classLoader = javaClass.classLoader!!,
            className = ChildTarget::class.java.name,
            methodName = "noSuchMethod",
        ) { chain -> chain.proceed() }
        assertTrue(missing.isFailure)
    }
}
