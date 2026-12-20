package com.modlab.sandbox.engine.binder.proxies

import android.os.IBinder
import android.view.WindowManager
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import com.modlab.sandbox.engine.binder.TypeBasedArgRewriter
import com.modlab.sandbox.engine.binder.loopback.BinderLoopbackDispatcher
import com.modlab.sandbox.engine.binder.loopback.LocalInterfaceBinder
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * System service proxy for `window` (`android.view.IWindowManager`) targeting Android 15-17+.
 *
 * Wraps `openSession` return values (`IWindowSession`) so `WindowManager.LayoutParams.packageName`
 * is rewritten by type to `hostPackageName`.
 */
class WindowManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptor("openSession", MethodInterceptor { interceptOpenSession(it) })
        registerInterceptors(
            "registerScreenRecordingCallback",
            "unregisterScreenRecordingCallback",
            interceptor = MethodInterceptor { interceptScreenRecordingCallback(it) },
        )
        registerInterceptors(
            "addWindowToken",
            "removeWindowToken",
            "getPreferredOptionsPanelGravity",
            "getInitialDisplaySize",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    private fun interceptScreenRecordingCallback(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "IWindowManager.${invocation.method.name} SecurityException degraded safely",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    private fun interceptOpenSession(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        val session = invocation.proceed() ?: return null
        return wrapWindowSession(session, invocation.method.name)
    }

    private fun wrapWindowSession(session: Any, methodName: String): Any {
        val interfaces = BinderReflection.collectAllInterfaces(session.javaClass)
        if (interfaces.isEmpty()) return session
        return try {
            val handler = WindowSessionHandler(session, binderContext)
            Proxy.newProxyInstance(
                session.javaClass.classLoader ?: javaClass.classLoader,
                interfaces,
                handler,
            )
        } catch (ex: Exception) {
            recordInvocationError(
                methodName = methodName,
                code = BinderErrorCodes.PROXY_CREATION_FAILED,
                message = "Failed wrapping IWindowSession; returning raw session",
                cause = ex,
            )
            session
        }
    }

    /**
     * Clears any pre-cached raw `IWindowSession` on `WindowManagerGlobal` without touching
     * `sWindowManagerService`, so Stub loopback mode forces fresh `openSession()` calls through
     * `IWindowManager$Stub` -> [WindowSessionHandler].
     */
    internal fun clearCachedWindowSession() {
        val wmgClass = (BinderReflection.findClass(WINDOW_MANAGER_GLOBAL_CLASS, SERVICE_NAME) as? AppResult.Success)
            ?.data ?: return
        BinderReflection.setFieldValue(
            target = null,
            clazz = wmgClass,
            fieldName = "sWindowSession",
            value = null,
            serviceName = SERVICE_NAME,
        )
    }

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        val wmgClassResult = BinderReflection.findClass(WINDOW_MANAGER_GLOBAL_CLASS, SERVICE_NAME)
        if (wmgClassResult is AppResult.Failure) return null
        val wmgClass = (wmgClassResult as AppResult.Success).data
        val resetResult = BinderReflection.setFieldValue(
            target = null,
            clazz = wmgClass,
            fieldName = "sWindowManagerService",
            value = proxyInterface,
            serviceName = SERVICE_NAME,
        )
        // Clear any pre-cached raw IWindowSession (e.g. from early host init) so ToastPresenter
        // and dialogs always obtain a WindowSessionHandler-wrapped session via openSession().
        BinderReflection.setFieldValue(
            target = null,
            clazz = wmgClass,
            fieldName = "sWindowSession",
            value = null,
            serviceName = SERVICE_NAME,
        )
        return (resetResult as? AppResult.Failure)?.let { failure ->
            binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "onPostInstall",
                code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                message = "ServiceManager hooked, but WindowManagerGlobal.sWindowManagerService update failed",
                cause = failure.error.cause,
            )
        }
    }

    private class WindowSessionHandler(private val target: Any, private val binderContext: BinderContext) :
        InvocationHandler {
        private var localBinder: IBinder? = null

        override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
            if (method.declaringClass == Any::class.java) {
                return handleObjectMethod(proxy, method, args)
            }
            if (method.name == "asBinder" && BinderLoopbackDispatcher.isActive()) {
                resolveLoopbackBinder(proxy)?.let { return it }
            }
            return invokeSessionTarget(method, args ?: emptyArray())
        }

        private fun handleObjectMethod(proxy: Any, method: Method, args: Array<Any?>?): Any? = when (method.name) {
            "equals" -> proxy === args?.firstOrNull()
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "WindowSessionProxy($target)"
            else -> null
        }

        private fun resolveLoopbackBinder(proxy: Any): IBinder? = localBinder ?: LocalInterfaceBinder.wrapOrFallback(
            rawTarget = target,
            wrappedProxy = proxy,
            descriptor = WINDOW_SESSION_INTERFACE,
        ).also { localBinder = it }

        private fun invokeSessionTarget(method: Method, safeArgs: Array<Any?>): Any? {
            rewriteWindowSessionArgs(safeArgs)
            return try {
                method.isAccessible = true
                if (safeArgs.isEmpty()) method.invoke(target) else method.invoke(target, *safeArgs)
            } catch (ex: InvocationTargetException) {
                throw ex.targetException ?: ex
            }
        }

        private fun rewriteWindowSessionArgs(args: Array<Any?>) {
            TypeBasedArgRewriter.rewriteAll(args, binderContext)
            for (arg in args) {
                if (
                    arg is WindowManager.LayoutParams &&
                    !arg.packageName.isNullOrBlank() &&
                    arg.packageName != binderContext.hostPackageName
                ) {
                    arg.packageName = binderContext.hostPackageName
                }
            }
        }
    }

    companion object {
        const val SERVICE_NAME = "window"
        private const val STUB_CLASS = "android.view.IWindowManager\$Stub"
        private const val WINDOW_SESSION_INTERFACE = "android.view.IWindowSession"
        private const val WINDOW_MANAGER_GLOBAL_CLASS = "android.view.WindowManagerGlobal"
    }
}
