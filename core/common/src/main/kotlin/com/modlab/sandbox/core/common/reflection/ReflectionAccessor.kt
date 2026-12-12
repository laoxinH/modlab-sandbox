package com.modlab.sandbox.core.common.reflection

import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Low-level reflection backend abstracting Android [HiddenApiBypass] from standard JVM reflection
 * so [HiddenApiReflector] remains 100% unit-testable on the JVM while using ART hidden-API bypass on Android 15+.
 */
interface ReflectionAccessor {
    fun loadClass(className: String, classLoader: ClassLoader?): Class<*>

    fun getDeclaredMethods(clazz: Class<*>): List<Method>

    fun getDeclaredConstructors(clazz: Class<*>): List<Constructor<*>>

    fun getDeclaredFields(clazz: Class<*>): List<Field>
}

object HiddenApiBypassAccessor : ReflectionAccessor {
    override fun loadClass(className: String, classLoader: ClassLoader?): Class<*> = if (classLoader != null) {
        Class.forName(className, false, classLoader)
    } else {
        Class.forName(className)
    }

    override fun getDeclaredMethods(clazz: Class<*>): List<Method> {
        val nativeMethods = runCatching { clazz.declaredMethods.toList() }.getOrDefault(emptyList())
        val bypassMethods = runCatching {
            HiddenApiBypass.getDeclaredMethods(clazz).filterIsInstance<Method>()
        }.getOrDefault(emptyList())
        return mergeUnique(nativeMethods, bypassMethods) { "${it.name}:${it.parameterTypes.contentToString()}" }
    }

    override fun getDeclaredConstructors(clazz: Class<*>): List<Constructor<*>> {
        val nativeCtors = runCatching { clazz.declaredConstructors.toList() }.getOrDefault(emptyList())
        val bypassCtors = runCatching {
            HiddenApiBypass.getDeclaredMethods(clazz).filterIsInstance<Constructor<*>>()
        }.getOrDefault(emptyList())
        return mergeUnique(nativeCtors, bypassCtors) { it.parameterTypes.contentToString() }
    }

    override fun getDeclaredFields(clazz: Class<*>): List<Field> {
        // Prefer real ART-initialized Fields once HiddenApiBypass.addHiddenApiExemptions("") is active;
        // avoids synthetic Field metadata mismatches on Android 16/17+ (API 36-37).
        val nativeFields = runCatching { clazz.declaredFields.toList() }.getOrDefault(emptyList())
        val bypassFields = runCatching {
            HiddenApiBypass.getInstanceFields(clazz) + HiddenApiBypass.getStaticFields(clazz)
        }.getOrDefault(emptyList())
        return mergeUnique(nativeFields, bypassFields) { it.name }
    }

    internal inline fun <T> mergeUnique(primary: List<T>, fallback: List<T>, keyOf: (T) -> String): List<T> {
        if (fallback.isEmpty()) return primary
        val seen = HashSet<String>(primary.size + fallback.size)
        val merged = ArrayList<T>(primary.size + fallback.size)
        for (item in primary) {
            if (seen.add(keyOf(item))) merged.add(item)
        }
        for (item in fallback) {
            if (seen.add(keyOf(item))) merged.add(item)
        }
        return merged
    }
}

object JvmReflectionAccessor : ReflectionAccessor {
    override fun loadClass(className: String, classLoader: ClassLoader?): Class<*> = if (classLoader != null) {
        Class.forName(className, false, classLoader)
    } else {
        Class.forName(className)
    }

    override fun getDeclaredMethods(clazz: Class<*>): List<Method> = clazz.declaredMethods.toList()

    override fun getDeclaredConstructors(clazz: Class<*>): List<Constructor<*>> = clazz.declaredConstructors.toList()

    override fun getDeclaredFields(clazz: Class<*>): List<Field> = clazz.declaredFields.toList()
}
