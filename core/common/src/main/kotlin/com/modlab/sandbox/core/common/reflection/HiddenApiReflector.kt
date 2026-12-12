package com.modlab.sandbox.core.common.reflection

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.error.runCatchingResult
import kotlinx.coroutines.CancellationException
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

data class ReflectionCacheStats(
    val classEntries: Int,
    val methodEntries: Int,
    val fuzzyMethodEntries: Int,
    val constructorEntries: Int,
    val fieldEntries: Int,
)

/**
 * Lightweight, APT-free Kotlin reflection wrapper built on [HiddenApiBypassAccessor].
 *
 * Features thread-safe lookup caching, superclass traversal, exact and fuzzy method matching,
 * and structured [AppResult]/[ModLabError] error mapping without throwing unchecked exceptions.
 */
class HiddenApiReflector(private val accessor: ReflectionAccessor = HiddenApiBypassAccessor) {
    private val classCache = ConcurrentHashMap<ClassKey, Class<*>>()
    private val methodCache = ConcurrentHashMap<MethodKey, Method>()
    private val fuzzyMethodCache = ConcurrentHashMap<FuzzyMethodKey, Method>()
    private val constructorCache = ConcurrentHashMap<ConstructorKey, Constructor<*>>()
    private val fieldCache = ConcurrentHashMap<FieldKey, Field>()

    fun findClass(className: String, classLoader: ClassLoader? = null): AppResult<Class<*>> {
        if (className.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "className",
                    code = "APP_VALID_REFLECT_001",
                    message = "Class name must not be blank",
                ),
            )
        }
        val key = ClassKey(className, System.identityHashCode(classLoader))
        classCache[key]?.let { return AppResult.Success(it) }
        return runCatchingResult(
            errorMapper = { cause ->
                reflectionError(
                    className = className,
                    memberName = "<class>",
                    code = CODE_CLASS_NOT_FOUND,
                    message = "Unable to load class $className",
                    cause = cause,
                )
            },
        ) {
            accessor.loadClass(className, classLoader).also { loaded ->
                classCache[key] = loaded
            }
        }
    }

    fun findMethod(clazz: Class<*>, methodName: String, vararg parameterTypes: Class<*>): AppResult<Method> {
        if (methodName.isBlank()) return blankMemberError("methodName")
        val paramList = parameterTypes.toList()
        val key = MethodKey(clazz, methodName, paramList)
        methodCache[key]?.let { return AppResult.Success(it) }
        return resolveHierarchyMember(clazz, methodName, CODE_METHOD_NOT_FOUND) { current ->
            accessor.getDeclaredMethods(current).firstOrNull { method ->
                method.name == methodName && MethodSignatureMatcher.matchesExact(method.parameterTypes, paramList)
            }
        }.alsoSuccess { resolved ->
            resolved.isAccessible = true
            methodCache[key] = resolved
        }
    }

    fun findMethodFuzzy(
        clazz: Class<*>,
        methodName: String,
        parameterTypes: List<Class<*>?> = emptyList(),
    ): AppResult<Method> {
        if (methodName.isBlank()) return blankMemberError("methodName")
        val key = FuzzyMethodKey(clazz, methodName, parameterTypes)
        fuzzyMethodCache[key]?.let { return AppResult.Success(it) }
        return runCatchingResult(
            errorMapper = { cause ->
                reflectionError(
                    className = clazz.name,
                    memberName = methodName,
                    code = CODE_METHOD_NOT_FOUND,
                    message = "Failed to fuzzy-resolve method $methodName on ${clazz.name}",
                    cause = cause,
                    extraContext = mapOf("expectedParams" to formatParamTypes(parameterTypes)),
                )
            },
        ) {
            val candidates = collectNamedMethods(clazz, methodName)
            MethodSignatureMatcher.selectBestFuzzyMatch(candidates, parameterTypes)
                ?: throw NoSuchMethodException(
                    "No fuzzy match for ${clazz.name}#$methodName(${formatParamTypes(parameterTypes)})",
                )
        }.alsoSuccess { resolved ->
            resolved.isAccessible = true
            fuzzyMethodCache[key] = resolved
        }
    }

    fun findConstructor(clazz: Class<*>, vararg parameterTypes: Class<*>): AppResult<Constructor<*>> {
        val paramList = parameterTypes.toList()
        val key = ConstructorKey(clazz, paramList)
        constructorCache[key]?.let { return AppResult.Success(it) }
        return runCatchingResult(
            errorMapper = { cause ->
                reflectionError(
                    className = clazz.name,
                    memberName = "<init>",
                    code = CODE_CONSTRUCTOR_NOT_FOUND,
                    message = "Constructor not found on ${clazz.name}",
                    cause = cause,
                    extraContext = mapOf("expectedParams" to formatParamTypes(paramList)),
                )
            },
        ) {
            accessor.getDeclaredConstructors(clazz).firstOrNull { ctor ->
                MethodSignatureMatcher.matchesExact(ctor.parameterTypes, paramList)
            } ?: throw NoSuchMethodException("${clazz.name}.<init>(${formatParamTypes(paramList)})")
        }.alsoSuccess { resolved ->
            resolved.isAccessible = true
            constructorCache[key] = resolved
        }
    }

    fun findField(clazz: Class<*>, fieldName: String): AppResult<Field> {
        if (fieldName.isBlank()) return blankMemberError("fieldName")
        val key = FieldKey(clazz, fieldName)
        fieldCache[key]?.let { return AppResult.Success(it) }
        return resolveHierarchyMember(clazz, fieldName, CODE_FIELD_NOT_FOUND) { current ->
            accessor.getDeclaredFields(current).firstOrNull { it.name == fieldName }
        }.alsoSuccess { resolved ->
            resolved.isAccessible = true
            fieldCache[key] = resolved
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun invokeMethod(method: Method, receiver: Any?, vararg args: Any?): AppResult<Any?> = try {
        method.isAccessible = true
        AppResult.Success(method.invoke(receiver, *args))
    } catch (ce: CancellationException) {
        throw ce
    } catch (ite: InvocationTargetException) {
        val target = ite.targetException ?: ite
        if (target is CancellationException) throw target
        AppResult.Failure(
            reflectionError(
                className = method.declaringClass.name,
                memberName = method.name,
                code = CODE_INVOKE_FAILED,
                message = "Target ${method.declaringClass.name}#${method.name} threw ${target::class.simpleName}",
                cause = target,
            ),
        )
    } catch (ex: Exception) {
        AppResult.Failure(
            reflectionError(
                className = method.declaringClass.name,
                memberName = method.name,
                code = CODE_INVOKE_FAILED,
                message = "Failed to invoke ${method.declaringClass.name}#${method.name}",
                cause = ex,
            ),
        )
    }

    fun getFieldValue(field: Field, receiver: Any?): AppResult<Any?> = runCatchingResult(
        errorMapper = { cause ->
            reflectionError(
                className = field.declaringClass.name,
                memberName = field.name,
                code = CODE_FIELD_ACCESS_FAILED,
                message = "Failed to read field ${field.declaringClass.name}#${field.name}",
                cause = cause,
            )
        },
    ) {
        field.isAccessible = true
        field.get(receiver)
    }

    fun setFieldValue(field: Field, receiver: Any?, value: Any?): AppResult<Unit> = runCatchingResult(
        errorMapper = { cause ->
            reflectionError(
                className = field.declaringClass.name,
                memberName = field.name,
                code = CODE_FIELD_ACCESS_FAILED,
                message = "Failed to write field ${field.declaringClass.name}#${field.name}",
                cause = cause,
            )
        },
    ) {
        field.isAccessible = true
        field.set(receiver, value)
    }

    fun clearCache() {
        classCache.clear()
        methodCache.clear()
        fuzzyMethodCache.clear()
        constructorCache.clear()
        fieldCache.clear()
    }

    fun cacheStats(): ReflectionCacheStats = ReflectionCacheStats(
        classEntries = classCache.size,
        methodEntries = methodCache.size,
        fuzzyMethodEntries = fuzzyMethodCache.size,
        constructorEntries = constructorCache.size,
        fieldEntries = fieldCache.size,
    )

    private fun collectNamedMethods(clazz: Class<*>, methodName: String): List<Method> {
        val collected = mutableListOf<Method>()
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            collected += accessor.getDeclaredMethods(current).filter { it.name == methodName }
            current = current.superclass
        }
        return collected
    }

    private fun <T> resolveHierarchyMember(
        clazz: Class<*>,
        memberName: String,
        errorCode: String,
        finder: (Class<*>) -> T?,
    ): AppResult<T> = runCatchingResult(
        errorMapper = { cause ->
            reflectionError(
                className = clazz.name,
                memberName = memberName,
                code = errorCode,
                message = "Member $memberName not found in hierarchy of ${clazz.name}",
                cause = cause,
            )
        },
    ) {
        var current: Class<*>? = clazz
        var found: T? = null
        while (current != null && found == null) {
            found = finder(current)
            current = current.superclass
        }
        found ?: throw NoSuchElementException("${clazz.name}#$memberName")
    }

    private fun blankMemberError(field: String): AppResult<Nothing> = AppResult.Failure(
        AppError.Validation(
            field = field,
            code = "APP_VALID_REFLECT_002",
            message = "$field must not be blank",
        ),
    )

    private fun reflectionError(
        className: String,
        memberName: String,
        code: String,
        message: String,
        cause: Throwable?,
        extraContext: Map<String, String> = emptyMap(),
    ): ModLabError = EngineError.Binder(
        serviceName = className,
        methodName = memberName,
        code = code,
        message = message,
        cause = cause,
        context = mapOf("className" to className, "memberName" to memberName) + extraContext,
    )

    private fun formatParamTypes(types: List<Class<*>?>): String =
        types.joinToString(separator = ",") { it?.name ?: "*" }

    private inline fun <T> AppResult<T>.alsoSuccess(action: (T) -> Unit): AppResult<T> {
        if (this is AppResult.Success) action(data)
        return this
    }

    private data class ClassKey(val className: String, val loaderId: Int)

    private data class MethodKey(val clazz: Class<*>, val name: String, val params: List<Class<*>>)

    private data class FuzzyMethodKey(val clazz: Class<*>, val name: String, val params: List<Class<*>?>)

    private data class ConstructorKey(val clazz: Class<*>, val params: List<Class<*>>)

    private data class FieldKey(val clazz: Class<*>, val name: String)

    companion object {
        const val CODE_CLASS_NOT_FOUND = "ENG_BINDER_REFLECT_001"
        const val CODE_METHOD_NOT_FOUND = "ENG_BINDER_REFLECT_002"
        const val CODE_CONSTRUCTOR_NOT_FOUND = "ENG_BINDER_REFLECT_003"
        const val CODE_FIELD_NOT_FOUND = "ENG_BINDER_REFLECT_004"
        const val CODE_INVOKE_FAILED = "ENG_BINDER_REFLECT_005"
        const val CODE_FIELD_ACCESS_FAILED = "ENG_BINDER_REFLECT_006"
    }
}
