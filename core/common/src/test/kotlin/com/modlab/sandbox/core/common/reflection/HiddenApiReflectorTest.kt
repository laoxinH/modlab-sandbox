package com.modlab.sandbox.core.common.reflection

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

private open class ReflectionBaseFixture {
    @Suppress("unused")
    private var baseSecret: String = "base-initial"

    @Suppress("unused")
    private fun inheritedOp(code: Int): String = "base:$code"
}

private class ReflectionChildFixture private constructor(private val tag: String) : ReflectionBaseFixture() {
    constructor() : this("default")

    @Suppress("unused")
    private fun startWork(pkg: String, flags: Int): String = "$tag:$pkg:$flags"

    @Suppress("unused")
    private fun startWork(pkg: CharSequence, userId: Int, extra: String, attribution: Any?): String =
        "$tag:$pkg:$userId:$extra:$attribution"

    @Suppress("unused")
    private fun overloaded(value: Int): Int = value * 2

    @Suppress("unused")
    private fun overloaded(value: String): Int = value.length

    @Suppress("unused")
    private fun failWithIllegalState(): Nothing = throw IllegalStateException("boom")

    @Suppress("unused")
    private fun failWithCancellation(): Nothing = throw CancellationException("cancelled-target")

    companion object {
        @Suppress("unused")
        private var staticCounter: Int = 42
    }
}

class HiddenApiReflectorTest {
    @Test
    fun `findClass caches successful lookup and validates blank input`() {
        val accessor = spyk(JvmReflectionAccessor)
        val reflector = HiddenApiReflector(accessor)

        val blankResult = reflector.findClass("   ")
        val blankFailure = assertInstanceOf(AppResult.Failure::class.java, blankResult)
        assertInstanceOf(AppError.Validation::class.java, blankFailure.error)

        val className = ReflectionChildFixture::class.java.name
        val first = reflector.findClass(className)
        val second = reflector.findClass(className)
        assertEquals(AppResult.Success(ReflectionChildFixture::class.java), first)
        assertEquals(first, second)
        verify(exactly = 1) { accessor.loadClass(className, null) }

        val missing = reflector.findClass("com.modlab.sandbox.NonExistentClass")
        val missingFailure = assertInstanceOf(AppResult.Failure::class.java, missing)
        val binderError = assertInstanceOf(EngineError.Binder::class.java, missingFailure.error)
        assertEquals(HiddenApiReflector.CODE_CLASS_NOT_FOUND, binderError.code)
    }

    @Test
    fun `findMethod resolves exact superclass and boxed signatures with caching`() {
        val accessor = spyk(JvmReflectionAccessor)
        val reflector = HiddenApiReflector(accessor)

        val exact = reflector.findMethod(
            ReflectionChildFixture::class.java,
            "startWork",
            String::class.java,
            Int::class.javaObjectType,
        )
        val method = assertInstanceOf(AppResult.Success::class.java, exact).data as java.lang.reflect.Method
        val output = reflector.invokeMethod(method, ReflectionChildFixture(), "com.demo", 7)
        assertEquals(AppResult.Success("default:com.demo:7"), output)

        val inherited = reflector.findMethod(
            ReflectionChildFixture::class.java,
            "inheritedOp",
            Int::class.javaPrimitiveType!!,
        )
        val inheritedMethod = assertInstanceOf(
            AppResult.Success::class.java,
            inherited,
        ).data as java.lang.reflect.Method
        assertEquals(AppResult.Success("base:9"), reflector.invokeMethod(inheritedMethod, ReflectionChildFixture(), 9))

        val cached = reflector.findMethod(
            ReflectionChildFixture::class.java,
            "startWork",
            String::class.java,
            Int::class.javaObjectType,
        )
        assertEquals(exact, cached)
        assertEquals(2, reflector.cacheStats().methodEntries)
    }

    @Test
    fun `findMethodFuzzy matches wildcards assignables and version-added parameters`() {
        val reflector = HiddenApiReflector(JvmReflectionAccessor)

        val wildcard = reflector.findMethodFuzzy(
            ReflectionChildFixture::class.java,
            "startWork",
            listOf(null, Int::class.javaPrimitiveType),
        )
        val wildcardMethod = assertInstanceOf(AppResult.Success::class.java, wildcard).data as java.lang.reflect.Method
        assertEquals(2, wildcardMethod.parameterCount)

        val subsequence = reflector.findMethodFuzzy(
            ReflectionChildFixture::class.java,
            "startWork",
            listOf(String::class.java, String::class.java, Any::class.java),
        )
        val subMethod = assertInstanceOf(AppResult.Success::class.java, subsequence).data as java.lang.reflect.Method
        assertEquals(4, subMethod.parameterCount)

        val overload = reflector.findMethodFuzzy(
            ReflectionChildFixture::class.java,
            "overloaded",
            listOf(CharSequence::class.java),
        )
        val overloadMethod = assertInstanceOf(AppResult.Success::class.java, overload).data as java.lang.reflect.Method
        assertEquals(String::class.java, overloadMethod.parameterTypes.single())

        val missing = reflector.findMethodFuzzy(
            ReflectionChildFixture::class.java,
            "doesNotExist",
            listOf(String::class.java),
        )
        val failure = assertInstanceOf(AppResult.Failure::class.java, missing)
        assertEquals(HiddenApiReflector.CODE_METHOD_NOT_FOUND, failure.error.code)
    }

    @Test
    fun `findConstructor and findField read write private static and inherited fields`() {
        val reflector = HiddenApiReflector(JvmReflectionAccessor)

        val ctorResult = reflector.findConstructor(ReflectionChildFixture::class.java, String::class.java)
        val ctor = assertInstanceOf(AppResult.Success::class.java, ctorResult).data as java.lang.reflect.Constructor<*>
        val instance = ctor.newInstance("custom") as ReflectionChildFixture

        val inheritedFieldResult = reflector.findField(ReflectionChildFixture::class.java, "baseSecret")
        val inheritedField =
            assertInstanceOf(AppResult.Success::class.java, inheritedFieldResult).data as java.lang.reflect.Field
        assertEquals(AppResult.Success("base-initial"), reflector.getFieldValue(inheritedField, instance))
        assertEquals(AppResult.Success(Unit), reflector.setFieldValue(inheritedField, instance, "updated"))
        assertEquals(AppResult.Success("updated"), reflector.getFieldValue(inheritedField, instance))

        val staticFieldResult = reflector.findField(ReflectionChildFixture::class.java, "staticCounter")
        val staticField =
            assertInstanceOf(AppResult.Success::class.java, staticFieldResult).data as java.lang.reflect.Field
        assertEquals(AppResult.Success(42), reflector.getFieldValue(staticField, null))

        val missingField = reflector.findField(ReflectionChildFixture::class.java, "missingField")
        assertEquals(
            HiddenApiReflector.CODE_FIELD_NOT_FOUND,
            assertInstanceOf(AppResult.Failure::class.java, missingField).error.code,
        )
    }

    @Test
    fun `invokeMethod unwraps target exception and rethrows CancellationException`() {
        val reflector = HiddenApiReflector(JvmReflectionAccessor)
        val instance = ReflectionChildFixture()

        val failingMethod = (
            reflector.findMethod(ReflectionChildFixture::class.java, "failWithIllegalState")
                as AppResult.Success
            ).data
        val invokeFailure = reflector.invokeMethod(failingMethod, instance)
        val failure = assertInstanceOf(AppResult.Failure::class.java, invokeFailure)
        assertEquals(HiddenApiReflector.CODE_INVOKE_FAILED, failure.error.code)
        assertInstanceOf(IllegalStateException::class.java, failure.error.cause)

        val cancellingMethod = (
            reflector.findMethod(ReflectionChildFixture::class.java, "failWithCancellation")
                as AppResult.Success
            ).data
        assertThrows(CancellationException::class.java) {
            reflector.invokeMethod(cancellingMethod, instance)
        }
    }

    @Test
    fun `concurrent cache lookups remain thread safe and clearCache resets stats`() {
        val reflector = HiddenApiReflector(JvmReflectionAccessor)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..24).map {
                Callable {
                    val method = reflector.findMethodFuzzy(
                        ReflectionChildFixture::class.java,
                        "startWork",
                        listOf(String::class.java, Int::class.javaPrimitiveType),
                    )
                    val field = reflector.findField(ReflectionChildFixture::class.java, "baseSecret")
                    method is AppResult.Success && field is AppResult.Success
                }
            }
            val results = executor.invokeAll(tasks).map { it.get() }
            assertTrue(results.all { it })
            assertEquals(1, reflector.cacheStats().fuzzyMethodEntries)
            assertEquals(1, reflector.cacheStats().fieldEntries)

            reflector.clearCache()
            assertEquals(ReflectionCacheStats(0, 0, 0, 0, 0), reflector.cacheStats())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `HiddenApiBypassAccessor returns real declared members without synthetic bypass traversal`() {
        val methods = HiddenApiBypassAccessor.getDeclaredMethods(ReflectionChildFixture::class.java)
        val constructors = HiddenApiBypassAccessor.getDeclaredConstructors(ReflectionChildFixture::class.java)
        val fields = HiddenApiBypassAccessor.getDeclaredFields(ReflectionChildFixture::class.java)

        assertTrue(methods.any { it.name == "startWork" && it.declaringClass == ReflectionChildFixture::class.java })
        assertTrue(constructors.any { it.parameterCount == 1 && it.parameterTypes[0] == String::class.java })
        assertTrue(fields.any { it.name == "tag" && it.declaringClass == ReflectionChildFixture::class.java })

        val defaultReflector = HiddenApiReflector()
        val foundMethod = defaultReflector.findMethod(
            ReflectionChildFixture::class.java,
            "inheritedOp",
            Int::class.javaPrimitiveType!!,
        )
        assertInstanceOf(AppResult.Success::class.java, foundMethod)
        val foundField = defaultReflector.findField(ReflectionChildFixture::class.java, "baseSecret")
        assertInstanceOf(AppResult.Success::class.java, foundField)
    }
}
