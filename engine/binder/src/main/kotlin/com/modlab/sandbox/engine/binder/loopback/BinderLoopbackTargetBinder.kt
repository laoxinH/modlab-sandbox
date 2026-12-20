package com.modlab.sandbox.engine.binder.loopback

import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.proxies.ActivityClientProxy
import com.modlab.sandbox.engine.binder.proxies.WindowManagerProxy
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.WeakHashMap

internal fun AbstractBinderProxy.bindLoopbackTarget(
    stubClass: String,
    passthroughGuard: NativePassthroughGuard,
): AppResult<Unit> = if (this is ActivityClientProxy) {
    when (val ctrlResult = resolveOriginalController()) {
        is AppResult.Failure -> ctrlResult

        is AppResult.Success -> {
            attachLoopbackTarget(wrapInterfaceWithPassthrough(ctrlResult.data, passthroughGuard))
            AppResult.Success(Unit)
        }
    }
} else {
    when (val binderResult = loopbackServiceManagerHook.getServiceBinder(serviceName)) {
        is AppResult.Failure -> binderResult
        is AppResult.Success -> bindLoopbackTargetForBinder(stubClass, binderResult.data, passthroughGuard)
    }
}

internal fun AbstractBinderProxy.bindLoopbackTargetForBinder(
    stubClass: String,
    originalBinder: IBinder,
    passthroughGuard: NativePassthroughGuard,
): AppResult<Unit> =
    when (val ifaceResult = loopbackServiceManagerHook.asInterface(serviceName, stubClass, originalBinder)) {
        is AppResult.Failure -> ifaceResult

        is AppResult.Success -> {
            attachLoopbackTarget(wrapInterfaceWithPassthrough(ifaceResult.data, passthroughGuard))
            if (this is WindowManagerProxy) {
                clearCachedWindowSession()
            }
            AppResult.Success(Unit)
        }
    }

internal fun AbstractBinderProxy.bindPerInstanceAutoTarget(
    stubClass: String,
    initialBinder: IBinder,
    passthroughGuard: NativePassthroughGuard,
    currentBinderProvider: () -> IBinder,
): AppResult<Unit> =
    when (val initialResult = loopbackServiceManagerHook.asInterface(serviceName, stubClass, initialBinder)) {
        is AppResult.Failure -> initialResult

        is AppResult.Success -> {
            val initialIface = initialResult.data
            val interfaces = BinderReflection.collectAllInterfaces(initialIface.javaClass)
            val cache = WeakHashMap<IBinder, Any>().apply { put(initialBinder, initialIface) }
            val router = if (interfaces.isEmpty()) {
                initialIface
            } else {
                createPerBinderRouter(
                    interfaces = interfaces,
                    initialIface = initialIface,
                    cache = cache,
                    stubClass = stubClass,
                    passthroughGuard = passthroughGuard,
                    currentBinderProvider = currentBinderProvider,
                )
            }
            attachLoopbackTarget(router)
            AppResult.Success(Unit)
        }
    }

private fun AbstractBinderProxy.createPerBinderRouter(
    interfaces: Array<Class<*>>,
    initialIface: Any,
    cache: WeakHashMap<IBinder, Any>,
    stubClass: String,
    passthroughGuard: NativePassthroughGuard,
    currentBinderProvider: () -> IBinder,
): Any = Proxy.newProxyInstance(
    initialIface.javaClass.classLoader ?: BinderLoopbackDispatcher::class.java.classLoader,
    interfaces,
) { _, method, args ->
    val activeBinder = currentBinderProvider()
    val targetIface = synchronized(cache) {
        cache[activeBinder] ?: (
            loopbackServiceManagerHook.asInterface(serviceName, stubClass, activeBinder) as? AppResult.Success
            )?.data?.also { cache[activeBinder] = it } ?: initialIface
    }
    passthroughGuard.runPassthrough {
        try {
            method.invoke(targetIface, *(args ?: emptyArray()))
        } catch (ex: InvocationTargetException) {
            throw ex.targetException ?: ex
        }
    }
}

private fun wrapInterfaceWithPassthrough(originalInterface: Any, passthroughGuard: NativePassthroughGuard): Any {
    val interfaces = BinderReflection.collectAllInterfaces(originalInterface.javaClass)
    if (interfaces.isEmpty()) return originalInterface
    return Proxy.newProxyInstance(
        originalInterface.javaClass.classLoader ?: BinderLoopbackDispatcher::class.java.classLoader,
        interfaces,
    ) { _, method, args ->
        passthroughGuard.runPassthrough {
            try {
                method.invoke(originalInterface, *(args ?: emptyArray()))
            } catch (ex: InvocationTargetException) {
                throw ex.targetException ?: ex
            }
        }
    }
}
