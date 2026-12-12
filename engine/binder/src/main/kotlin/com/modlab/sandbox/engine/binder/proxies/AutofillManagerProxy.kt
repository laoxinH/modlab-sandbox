package com.modlab.sandbox.engine.binder.proxies

import android.os.Bundle
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import java.lang.reflect.Method

/**
 * System service proxy for `autofill` (`android.view.autofill.IAutoFillManager`) targeting
 * Android 15-17+.
 *
 * Rewrites guest `ComponentName`, `packageName`, and `AttributionSource` via type-based matching
 * and immediately completes `IResultReceiver` arguments on session/client queries so
 * `SyncResultReceiver` never blocks the main thread for 5000ms awaiting a rejected oneway call.
 */
class AutofillManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptors(
            "addClient",
            "startSession",
            "isServiceEnabled",
            "isServiceSupported",
            "getAutofillServiceComponentName",
            "getFillEventHistory",
            "getAvailableFieldClassificationAlgorithms",
            "getDefaultFieldClassificationAlgorithm",
            "getUserData",
            "getUserDataId",
            interceptor = MethodInterceptor { interceptAsyncAutofillQuery(it) },
        )
        registerInterceptors(
            "updateSession",
            "finishSession",
            "cancelSession",
            "removeClient",
            "setAutofillFailure",
            "setHasCallback",
            "disableOwnedAutofillServices",
            "hasEnabledAutofillServices",
            "setUserData",
            "onPendingSaveUi",
            interceptor = MethodInterceptor { interceptSafeForward(it) },
        )
    }

    override fun onUnmatchedMethod(invocation: InvocationContext): Any? = interceptSafeForward(invocation)

    private fun interceptAsyncAutofillQuery(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        val resultCode = if (invocation.method.name == METHOD_START_SESSION) NO_SESSION else RESULT_DISABLED
        if (completeResultReceivers(invocation.args, resultCode)) {
            return emptyFallbackForReturnType(invocation)
        }
        return proceedSafely(invocation, resultCode)
    }

    private fun interceptSafeForward(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        return proceedSafely(invocation, RESULT_DISABLED)
    }

    private fun proceedSafely(invocation: InvocationContext, fallbackCode: Int): Any? = try {
        invocation.proceed()
    } catch (ex: SecurityException) {
        completeResultReceivers(invocation.args, fallbackCode)
        recordInvocationError(
            methodName = invocation.method.name,
            code = BinderErrorCodes.SECURITY_DEGRADED,
            message = "AutofillService.${invocation.method.name} rejected guest; degraded cleanly",
            cause = ex,
        )
        emptyFallbackForReturnType(invocation)
    } catch (ex: IllegalArgumentException) {
        completeResultReceivers(invocation.args, fallbackCode)
        recordInvocationError(
            methodName = invocation.method.name,
            code = BinderErrorCodes.SECURITY_DEGRADED,
            message = "AutofillService.${invocation.method.name} invalid guest arg; degraded cleanly",
            cause = ex,
        )
        emptyFallbackForReturnType(invocation)
    }

    private fun completeResultReceivers(args: Array<Any?>, resultCode: Int): Boolean {
        var completed = false
        for (arg in args) {
            val sendMethod = arg?.let(::findResultReceiverSendMethod) ?: continue
            runCatching {
                sendMethod.isAccessible = true
                sendMethod.invoke(arg, resultCode, null)
                completed = true
            }
        }
        return completed
    }

    private fun findResultReceiverSendMethod(candidate: Any): Method? {
        val clazz = candidate.javaClass
        val isReceiverType = isResultReceiverClass(clazz)
        if (!isReceiverType) return null
        return runCatching {
            clazz.getMethod(METHOD_SEND, Int::class.javaPrimitiveType, Bundle::class.java)
        }.getOrNull()
    }

    private fun isResultReceiverClass(clazz: Class<*>): Boolean {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            if (current.name == RESULT_RECEIVER_INTERFACE || current.name.endsWith(RESULT_RECEIVER_SUFFIX)) {
                return true
            }
            if (current.interfaces.any {
                    it.name == RESULT_RECEIVER_INTERFACE ||
                        it.name.endsWith(RESULT_RECEIVER_SUFFIX)
                }
            ) {
                return true
            }
            current = current.superclass
        }
        return false
    }

    private fun emptyFallbackForReturnType(invocation: InvocationContext): Any? = when (invocation.method.returnType) {
        Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> false

        Int::class.javaPrimitiveType, Int::class.javaObjectType ->
            if (invocation.method.name == METHOD_START_SESSION) NO_SESSION else 0

        else -> invocation.defaultReturnValue()
    }

    companion object {
        const val SERVICE_NAME = "autofill"
        const val NO_SESSION = Int.MAX_VALUE
        const val RESULT_DISABLED = 0
        private const val METHOD_START_SESSION = "startSession"
        private const val METHOD_SEND = "send"
        private const val STUB_CLASS = "android.view.autofill.IAutoFillManager\$Stub"
        private const val RESULT_RECEIVER_INTERFACE = "com.android.internal.os.IResultReceiver"
        private const val RESULT_RECEIVER_SUFFIX = "IResultReceiver"
    }
}
