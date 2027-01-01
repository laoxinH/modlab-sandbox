package com.modlab.sandbox.core.common.reflection

import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Low-level reflection backend abstracting Android runtime reflection from standard JVM reflection
 * so [HiddenApiReflector] remains 100% unit-testable on the JVM while running safely on Android 15–17+.
 */
interface ReflectionAccessor {
    fun loadClass(className: String, classLoader: ClassLoader?): Class<*>

    fun getDeclaredMethods(clazz: Class<*>): List<Method>

    fun getDeclaredConstructors(clazz: Class<*>): List<Constructor<*>>

    fun getDeclaredFields(clazz: Class<*>): List<Field>
}

/**
 * Android runtime [ReflectionAccessor] backed exclusively by real ART reflection mirrors.
 *
 * IMPORTANT (Android 17 / API 37 native crash fix):
 * Never traverse or merge synthetic member mirrors produced by `HiddenApiBypass.getDeclaredMethods` /
 * `getInstanceFields` / `getStaticFields`. On Android 17+, those synthetic mirrors may carry a null
 * `ArtField`/`ArtMethod` declaring class, causing a native SIGSEGV inside
 * `art::ArtField::ResolveNameString` rather than a catchable Java exception.
 *
 * Runtime hidden-API access is already enabled via `HiddenApiBridge.exemptAll()` in `:p0..:p15`
 * guest processes and via targeted `ISOLATED_HIDDEN_API_PREFIXES` exemptions in `:iso0..:iso3`
 * isolated processes, so standard ART `declared*` lists are both complete and crash-free.
 */
object HiddenApiBypassAccessor : ReflectionAccessor {
    override fun loadClass(className: String, classLoader: ClassLoader?): Class<*> = if (classLoader != null) {
        Class.forName(className, false, classLoader)
    } else {
        Class.forName(className)
    }

    override fun getDeclaredMethods(clazz: Class<*>): List<Method> =
        runCatching { clazz.declaredMethods.toList() }.getOrDefault(emptyList())

    override fun getDeclaredConstructors(clazz: Class<*>): List<Constructor<*>> =
        runCatching { clazz.declaredConstructors.toList() }.getOrDefault(emptyList())

    override fun getDeclaredFields(clazz: Class<*>): List<Field> =
        runCatching { clazz.declaredFields.toList() }.getOrDefault(emptyList())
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
