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

    override fun getDeclaredMethods(clazz: Class<*>): List<Method> =
        HiddenApiBypass.getDeclaredMethods(clazz).filterIsInstance<Method>()

    override fun getDeclaredConstructors(clazz: Class<*>): List<Constructor<*>> =
        HiddenApiBypass.getDeclaredMethods(clazz).filterIsInstance<Constructor<*>>()

    override fun getDeclaredFields(clazz: Class<*>): List<Field> =
        HiddenApiBypass.getInstanceFields(clazz) + HiddenApiBypass.getStaticFields(clazz)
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
