package com.modlab.sandbox.sdk.hookdsl

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/**
 * Safe reflection lookup helpers for libxposed API 102 modules.
 */
fun ClassLoader.findClassOrNull(className: String): Class<*>? = findClassResult(className).getOrNull()

fun ClassLoader.findClassResult(className: String): Result<Class<*>> = try {
    Result.success(Class.forName(className, false, this))
} catch (ex: ClassNotFoundException) {
    Result.failure(ex)
} catch (ex: LinkageError) {
    Result.failure(ex)
}

fun Class<*>.findMethodOrNull(methodName: String, vararg parameterTypes: Class<*>): Method? =
    findMethodResult(methodName, *parameterTypes).getOrNull()

fun Class<*>.findMethodResult(methodName: String, vararg parameterTypes: Class<*>): Result<Method> {
    var cursor: Class<*>? = this
    while (cursor != null) {
        val found = tryDeclaredMethod(cursor, methodName, parameterTypes)
        if (found != null) {
            found.isAccessible = true
            return Result.success(found)
        }
        cursor = cursor.superclass
    }
    return Result.failure(
        NoSuchMethodException("${this.name}#$methodName(${parameterTypes.joinToString { it.simpleName }})"),
    )
}

fun <T> Class<T>.findConstructorOrNull(vararg parameterTypes: Class<*>): Constructor<T>? =
    findConstructorResult(*parameterTypes).getOrNull()

fun <T> Class<T>.findConstructorResult(vararg parameterTypes: Class<*>): Result<Constructor<T>> = try {
    val ctor = getDeclaredConstructor(*parameterTypes)
    ctor.isAccessible = true
    Result.success(ctor)
} catch (ex: NoSuchMethodException) {
    Result.failure(ex)
} catch (ex: SecurityException) {
    Result.failure(ex)
}

fun Class<*>.findMethodsByName(methodName: String, parameterCount: Int? = null): List<Method> {
    val matched = mutableListOf<Method>()
    var cursor: Class<*>? = this
    while (cursor != null) {
        cursor.declaredMethods
            .filter { method ->
                method.name == methodName && (parameterCount == null || method.parameterCount == parameterCount)
            }
            .forEach { method ->
                method.isAccessible = true
                matched.add(method)
            }
        cursor = cursor.superclass
    }
    return matched
}

fun XposedInterface.interceptMethod(
    classLoader: ClassLoader,
    className: String,
    methodName: String,
    parameterTypes: Array<Class<*>> = emptyArray(),
    priority: Int = XposedInterface.PRIORITY_DEFAULT,
    block: (XposedInterface.Chain) -> Any?,
): Result<XposedInterface.HookHandle> = classLoader
    .findClassResult(className)
    .mapCatching { clazz ->
        val method = clazz.findMethodResult(methodName, *parameterTypes).getOrThrow()
        intercept(target = method, priority = priority, block = block)
    }

private fun tryDeclaredMethod(clazz: Class<*>, methodName: String, parameterTypes: Array<out Class<*>>): Method? =
    clazz.declaredMethods.firstOrNull { method ->
        method.name == methodName && method.parameterTypes.contentEquals(parameterTypes)
    }
