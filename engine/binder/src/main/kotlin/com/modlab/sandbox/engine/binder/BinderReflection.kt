package com.modlab.sandbox.engine.binder

import com.modlab.sandbox.core.common.HiddenApiBridge
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight Android 15+ hidden-API reflection utility for `engine:binder`.
 *
 * Uses [HiddenApiBridge.exemptAll] once on first access and converts all reflection failures
 * into structured [EngineError.Binder] results without throwing raw [RuntimeException].
 */
internal object BinderReflection {
    private val hiddenApiExempted = AtomicBoolean(false)
    private val classCache = ConcurrentHashMap<String, Class<*>>()
    private val fieldCache = ConcurrentHashMap<String, Field>()
    private val methodCache = ConcurrentHashMap<String, Method>()

    @Volatile
    var lastExemptionFailure: Throwable? = null
        private set

    fun ensureHiddenApiExempt(): Boolean {
        if (hiddenApiExempted.compareAndSet(false, true)) {
            return try {
                HiddenApiBridge.exemptAll()
            } catch (ex: Exception) {
                lastExemptionFailure = ex
                hiddenApiExempted.set(false)
                false
            } catch (ex: LinkageError) {
                lastExemptionFailure = ex
                hiddenApiExempted.set(false)
                false
            }
        }
        return true
    }

    fun findClass(
        className: String,
        serviceName: String,
        classLoader: ClassLoader? = BinderReflection::class.java.classLoader,
    ): AppResult<Class<*>> {
        ensureHiddenApiExempt()
        classCache[className]?.let { return AppResult.Success(it) }
        return try {
            val clazz = Class.forName(className, false, classLoader)
            classCache[className] = clazz
            AppResult.Success(clazz)
        } catch (ex: Exception) {
            AppResult.Failure(
                EngineError.Binder(
                    serviceName = serviceName,
                    methodName = "findClass",
                    code = BinderErrorCodes.REFLECTION_CLASS_NOT_FOUND,
                    message = "Unable to resolve class $className",
                    cause = ex,
                    context = mapOf("className" to className),
                ),
            )
        }
    }

    fun findField(clazz: Class<*>, fieldName: String, serviceName: String): AppResult<Field> {
        ensureHiddenApiExempt()
        val key = "${clazz.name}#$fieldName"
        fieldCache[key]?.let { return AppResult.Success(it) }
        val resolved = resolveFieldInHierarchy(clazz, fieldName)
        return if (resolved != null) {
            fieldCache[key] = resolved
            AppResult.Success(resolved)
        } else {
            AppResult.Failure(
                EngineError.Binder(
                    serviceName = serviceName,
                    methodName = "findField",
                    code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                    message = "Field $fieldName not found in ${clazz.name}",
                    context = mapOf("className" to clazz.name, "fieldName" to fieldName),
                ),
            )
        }
    }

    fun getFieldValue(target: Any?, clazz: Class<*>, fieldName: String, serviceName: String): AppResult<Any?> {
        val fieldResult = findField(clazz, fieldName, serviceName)
        if (fieldResult is AppResult.Failure) return fieldResult
        val field = (fieldResult as AppResult.Success).data
        return try {
            AppResult.Success(field.get(target))
        } catch (ex: Exception) {
            AppResult.Failure(
                EngineError.Binder(
                    serviceName = serviceName,
                    methodName = "getField:$fieldName",
                    code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                    message = "Failed reading field $fieldName on ${clazz.name}",
                    cause = ex,
                    context = mapOf("className" to clazz.name, "fieldName" to fieldName),
                ),
            )
        }
    }

    fun setFieldValue(
        target: Any?,
        clazz: Class<*>,
        fieldName: String,
        value: Any?,
        serviceName: String,
    ): AppResult<Unit> {
        val fieldResult = findField(clazz, fieldName, serviceName)
        if (fieldResult is AppResult.Failure) return fieldResult
        val field = (fieldResult as AppResult.Success).data
        return try {
            field.set(target, value)
            AppResult.Success(Unit)
        } catch (ex: Exception) {
            AppResult.Failure(
                EngineError.Binder(
                    serviceName = serviceName,
                    methodName = "setField:$fieldName",
                    code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                    message = "Failed writing field $fieldName on ${clazz.name}",
                    cause = ex,
                    context = mapOf("className" to clazz.name, "fieldName" to fieldName),
                ),
            )
        }
    }

    fun findMethod(
        clazz: Class<*>,
        methodName: String,
        paramTypes: Array<Class<*>>,
        serviceName: String,
    ): AppResult<Method> {
        ensureHiddenApiExempt()
        val key = buildMethodCacheKey(clazz, methodName, paramTypes)
        methodCache[key]?.let { return AppResult.Success(it) }
        val resolved = resolveMethodInHierarchy(clazz, methodName, paramTypes)
        return if (resolved != null) {
            methodCache[key] = resolved
            AppResult.Success(resolved)
        } else {
            AppResult.Failure(
                EngineError.Binder(
                    serviceName = serviceName,
                    methodName = methodName,
                    code = BinderErrorCodes.REFLECTION_METHOD_FAILED,
                    message = "Method $methodName not found in ${clazz.name}",
                    context = mapOf("className" to clazz.name),
                ),
            )
        }
    }

    fun invokeMethod(
        target: Any?,
        clazz: Class<*>,
        methodName: String,
        paramTypes: Array<Class<*>>,
        args: Array<Any?>,
        serviceName: String,
    ): AppResult<Any?> {
        val methodResult = findMethod(clazz, methodName, paramTypes, serviceName)
        if (methodResult is AppResult.Failure) return methodResult
        return invokeResolvedMethod(
            method = (methodResult as AppResult.Success).data,
            target = target,
            args = args,
            serviceName = serviceName,
            ownerClassName = clazz.name,
        )
    }

    fun invokeResolvedMethod(
        method: Method,
        target: Any?,
        args: Array<Any?>,
        serviceName: String,
        ownerClassName: String = method.declaringClass.name,
    ): AppResult<Any?> = try {
        AppResult.Success(method.invoke(target, *args))
    } catch (ex: InvocationTargetException) {
        AppResult.Failure(
            EngineError.Binder(
                serviceName = serviceName,
                methodName = method.name,
                code = BinderErrorCodes.REFLECTION_METHOD_FAILED,
                message = "Invocation of $ownerClassName.${method.name} threw an exception",
                cause = ex.targetException ?: ex,
                context = mapOf("className" to ownerClassName),
            ),
        )
    } catch (ex: Exception) {
        AppResult.Failure(
            EngineError.Binder(
                serviceName = serviceName,
                methodName = method.name,
                code = BinderErrorCodes.REFLECTION_METHOD_FAILED,
                message = "Failed invoking $ownerClassName.${method.name}",
                cause = ex,
                context = mapOf("className" to ownerClassName),
            ),
        )
    }

    fun collectAllInterfaces(targetClass: Class<*>): Array<Class<*>> {
        val interfaces = LinkedHashSet<Class<*>>()
        var current: Class<*>? = targetClass
        while (current != null) {
            collectInterfacesRecursive(current, interfaces)
            current = current.superclass
        }
        return interfaces.toTypedArray()
    }

    private fun collectInterfacesRecursive(clazz: Class<*>, sink: MutableSet<Class<*>>) {
        for (iface in clazz.interfaces) {
            if (sink.add(iface)) {
                collectInterfacesRecursive(iface, sink)
            }
        }
    }

    private fun resolveFieldInHierarchy(startClass: Class<*>, fieldName: String): Field? {
        var current: Class<*>? = startClass
        while (current != null) {
            val field = current.declaredFields.firstOrNull { it.name == fieldName }
            if (field != null) {
                field.isAccessible = true
                return field
            }
            current = current.superclass
        }
        return null
    }

    private fun buildMethodCacheKey(clazz: Class<*>, methodName: String, paramTypes: Array<Class<*>>): String {
        val signature = paramTypes.joinToString(separator = ",") { it.name }
        return "${clazz.name}#$methodName($signature)"
    }

    private fun resolveMethodInHierarchy(
        startClass: Class<*>,
        methodName: String,
        paramTypes: Array<Class<*>>,
    ): Method? {
        var current: Class<*>? = startClass
        while (current != null) {
            val method = current.declaredMethods.firstOrNull {
                it.name == methodName && it.parameterTypes.contentEquals(paramTypes)
            }
            if (method != null) {
                method.isAccessible = true
                return method
            }
            current = current.superclass
        }
        return collectAllInterfaces(startClass).firstNotNullOfOrNull { iface ->
            iface.declaredMethods.firstOrNull {
                it.name == methodName && it.parameterTypes.contentEquals(paramTypes)
            }?.also { it.isAccessible = true }
        }
    }
}
