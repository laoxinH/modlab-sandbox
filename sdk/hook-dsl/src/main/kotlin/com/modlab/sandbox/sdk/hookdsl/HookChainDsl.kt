package com.modlab.sandbox.sdk.hookdsl

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable

fun XposedInterface.intercept(
    target: Executable,
    priority: Int = XposedInterface.PRIORITY_DEFAULT,
    exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.DEFAULT,
    id: String? = null,
    block: (XposedInterface.Chain) -> Any?,
): XposedInterface.HookHandle = hook(target)
    .setPriority(priority)
    .setExceptionMode(exceptionMode)
    .setId(id)
    .intercept(XposedInterface.Hooker { chain -> block(chain) })

fun XposedInterface.hookWith(
    target: Executable,
    configure: HookConfigScope.() -> Unit,
    block: (XposedInterface.Chain) -> Any?,
): XposedInterface.HookHandle {
    val scope = HookConfigScope().apply(configure)
    return intercept(
        target = target,
        priority = scope.priority,
        exceptionMode = scope.exceptionMode,
        id = scope.id,
        block = block,
    )
}

/**
 * Short-circuits the call chain and returns the value produced by [replacement] without invoking original.
 */
fun <R> XposedInterface.replaceResult(
    target: Executable,
    priority: Int = XposedInterface.PRIORITY_DEFAULT,
    exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.DEFAULT,
    id: String? = null,
    replacement: (XposedInterface.Chain) -> R,
): XposedInterface.HookHandle = intercept(target, priority, exceptionMode, id) { chain ->
    replacement(chain)
}

/**
 * Short-circuits the call chain and always returns [constantValue].
 */
fun <R> XposedInterface.returnConstant(
    target: Executable,
    constantValue: R,
    priority: Int = XposedInterface.PRIORITY_DEFAULT,
    id: String? = null,
): XposedInterface.HookHandle = replaceResult(target = target, priority = priority, id = id) {
    constantValue
}

/**
 * Pre-call sugar over API 102 [XposedInterface.Chain]: executes [onBefore] prior to proceeding.
 * Returning a non-null [Array] replaces the invocation arguments forwarded down the chain.
 */
fun XposedInterface.beforeCall(
    target: Executable,
    priority: Int = XposedInterface.PRIORITY_DEFAULT,
    exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.DEFAULT,
    id: String? = null,
    onBefore: (XposedInterface.Chain) -> Array<Any?>?,
): XposedInterface.HookHandle = intercept(target, priority, exceptionMode, id) { chain ->
    val updatedArgs = onBefore(chain)
    if (updatedArgs != null) chain.proceed(updatedArgs) else chain.proceed()
}

/**
 * Post-call sugar over API 102 [XposedInterface.Chain]: invokes [XposedInterface.Chain.proceed] first
 * and transforms its return value via [onAfter].
 */
@Suppress("UNCHECKED_CAST")
fun <R> XposedInterface.afterCall(
    target: Executable,
    priority: Int = XposedInterface.PRIORITY_DEFAULT,
    exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.DEFAULT,
    id: String? = null,
    onAfter: (chain: XposedInterface.Chain, result: R) -> R,
): XposedInterface.HookHandle = intercept(target, priority, exceptionMode, id) { chain ->
    val originalResult = chain.proceed() as R
    onAfter(chain, originalResult)
}

/**
 * Intercepts exceptions thrown downstream in [XposedInterface.Chain.proceed] and lets [onError]
 * either recover with a fallback return value or rethrow.
 */
@Suppress("TooGenericExceptionCaught")
fun XposedInterface.onCallError(
    target: Executable,
    priority: Int = XposedInterface.PRIORITY_DEFAULT,
    exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.DEFAULT,
    id: String? = null,
    onError: (chain: XposedInterface.Chain, throwable: Throwable) -> Any?,
): XposedInterface.HookHandle = intercept(target, priority, exceptionMode, id) { chain ->
    try {
        chain.proceed()
    } catch (t: Throwable) {
        onError(chain, t)
    }
}

inline fun <reified T> XposedInterface.Chain.argAs(index: Int): T = getArg(index) as T

inline fun <reified T> XposedInterface.Chain.argOrNull(index: Int): T? {
    val currentArgs = args
    return if (index in currentArgs.indices) currentArgs[index] as? T else null
}

inline fun <reified T> XposedInterface.Chain.thisAs(): T = thisObject as T

inline fun <reified T> XposedInterface.Chain.thisOrNull(): T? = thisObject as? T

fun XposedInterface.Chain.proceedWithArgs(vararg newArgs: Any?): Any? {
    val boxed = Array<Any?>(newArgs.size) { index -> newArgs[index] }
    return proceed(boxed)
}

fun XposedInterface.Chain.proceedWithModifiedArg(index: Int, newValue: Any?): Any? {
    val updated = args.toTypedArray()
    updated[index] = newValue
    return proceed(updated)
}
