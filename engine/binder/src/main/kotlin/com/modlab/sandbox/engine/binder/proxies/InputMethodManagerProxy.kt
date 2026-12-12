package com.modlab.sandbox.engine.binder.proxies

import android.os.IBinder
import android.view.inputmethod.EditorInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * System service proxy for `input_method` (`com.android.internal.view.IInputMethodManager`)
 * targeting Android 15-17+.
 *
 * Scans Binder arguments by type for [EditorInfo], rewriting `editorInfo.packageName` from
 * guest package to host package alongside standard `String` / `AttributionSource` rewriting.
 */
class InputMethodManagerProxy(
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
            "startInputOrWindowGainedFocus",
            "startInputOrWindowGainedFocusAsync",
            "showSoftInput",
            "hideSoftInput",
            "addClient",
            "finishInput",
            "removeImeSurfaceFromWindowAsync",
            "startStylusHandwriting",
            "acceptStylusHandwritingDelegation",
            "prepareStylusHandwritingDelegation",
            interceptor = MethodInterceptor { interceptInputMethodCall(it) },
        )
    }

    override fun onUnmatchedMethod(invocation: InvocationContext): Any? = interceptInputMethodCall(invocation)

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        refreshGlobalInvokerCache(proxyInterface)
        refreshLegacySingletonCache(proxyInterface)
        return null
    }

    private fun interceptInputMethodCall(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        rewriteEditorInfoArgs(invocation.args)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "InputMethodService.${invocation.method.name} rejected guest; degraded cleanly",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    private fun rewriteEditorInfoArgs(args: Array<Any?>) {
        val guestPkg = binderContext.guestPackageName
        val hostPkg = binderContext.hostPackageName
        for (arg in args) {
            when (arg) {
                is EditorInfo -> if (arg.packageName == guestPkg) {
                    arg.packageName = hostPkg
                }

                is Array<*> -> arg.forEach { item ->
                    if (item is EditorInfo && item.packageName == guestPkg) {
                        item.packageName = hostPkg
                    }
                }
            }
        }
    }

    private fun refreshGlobalInvokerCache(proxyInterface: Any) {
        val invokerClass = (BinderReflection.findClass(GLOBAL_INVOKER_CLASS, SERVICE_NAME) as? AppResult.Success)
            ?.data ?: return
        BinderReflection.setFieldValue(
            target = null,
            clazz = invokerClass,
            fieldName = "sServiceCache",
            value = proxyInterface,
            serviceName = SERVICE_NAME,
        )
    }

    private fun refreshLegacySingletonCache(proxyInterface: Any) {
        val immClass = (BinderReflection.findClass(IMM_CLASS, SERVICE_NAME) as? AppResult.Success)
            ?.data ?: return
        val instance = (BinderReflection.getFieldValue(null, immClass, "sInstance", SERVICE_NAME) as? AppResult.Success)
            ?.data ?: return
        BinderReflection.setFieldValue(
            target = instance,
            clazz = immClass,
            fieldName = "mService",
            value = proxyInterface,
            serviceName = SERVICE_NAME,
        )
    }

    companion object {
        const val SERVICE_NAME = "input_method"
        private const val STUB_CLASS = "com.android.internal.view.IInputMethodManager\$Stub"
        private const val GLOBAL_INVOKER_CLASS = "android.view.inputmethod.IInputMethodManagerGlobalInvoker"
        private const val IMM_CLASS = "android.view.inputmethod.InputMethodManager"
    }
}
