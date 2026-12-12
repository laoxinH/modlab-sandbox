package com.modlab.sandbox.engine.binder

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Context passed to a [MethodInterceptor] for a single Binder IPC invocation.
 */
class InvocationContext(
    val serviceName: String,
    val method: Method,
    val target: Any,
    val args: Array<Any?>,
    val binderContext: BinderContext,
) {
    /**
     * Proceeds to the underlying Binder target method, unwrapping [InvocationTargetException].
     */
    fun proceed(): Any? = try {
        method.isAccessible = true
        if (args.isEmpty()) {
            method.invoke(target)
        } else {
            method.invoke(target, *args)
        }
    } catch (ex: InvocationTargetException) {
        throw ex.targetException ?: ex
    }

    /**
     * Convenience wrapper for [TypeBasedArgRewriter.rewriteAll] operating on [args].
     */
    fun rewriteArgs(options: RewriteOptions = RewriteOptions.DEFAULT): RewriteStats =
        TypeBasedArgRewriter.rewriteAll(args, binderContext, options)

    /**
     * Returns the first argument matching [clazz] by runtime type (zero hardcoded indices).
     */
    fun <T : Any> firstArgOfType(clazz: Class<T>): T? {
        for (arg in args) {
            if (clazz.isInstance(arg)) {
                return clazz.cast(arg)
            }
        }
        return null
    }

    /**
     * Returns a safe default value matching [method]'s return type for degraded fallbacks.
     */
    fun defaultReturnValue(): Any? = defaultValueForType(method.returnType)
}

/**
 * Intercepts a specific method on a Binder system service proxy.
 */
fun interface MethodInterceptor {
    fun intercept(invocation: InvocationContext): Any?
}

/**
 * Standard interceptor that rewrites arguments by type and forwards the call to the target service.
 */
class RewriteArgsInterceptor(private val options: RewriteOptions = RewriteOptions.DEFAULT) : MethodInterceptor {
    override fun intercept(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(options)
        return invocation.proceed()
    }
}
