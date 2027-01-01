package com.modlab.sandbox.core.common.reflection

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

    /*
     * IMPORTANT (Android 17 / API 37 crash fix):
     * Never return member mirrors synthesized by HiddenApiBypass (getDeclaredMethods /
     * getInstanceFields / getStaticFields). Their backing ArtField/ArtMethod may carry a null
     * declaring class, and touching Field.getName() / Method.getParameterTypes() on such an object
     * segfaults natively inside libart (art::ArtField::ResolveNameString) instead of throwing.
     * HiddenApiBridge.exemptAll() already registers addHiddenApiExemptions(""), so the standard
     * ART reflection lists below are complete and safe to use.
     */
    override fun getDeclaredMethods(clazz: Class<*>): List<Method> =
        runCatching { clazz.declaredMethods.toList() }.getOrDefault(emptyList())

    override fun getDeclaredConstructors(clazz: Class<*>): List<Constructor<*>> =
        runCatching { clazz.declaredConstructors.toList() }.getOrDefault(emptyList())

    override fun getDeclaredFields(clazz: Class<*>): List<Field> =
        runCatching { clazz.declaredFields.toList() }.getOrDefault(emptyList())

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
