package com.modlab.sandbox.engine.binder.proxies

import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.RewriteOptions
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import java.lang.reflect.Proxy

/**
 * Lightweight dynamic Binder proxy for secondary Java AIDL system services not covered by a
 * specialized proxy. Rewrites guest package strings and `AttributionSource` arguments via
 * [com.modlab.sandbox.engine.binder.TypeBasedArgRewriter] while forwarding all calls transparently.
 */
class GenericPackageRewriteProxy(
    serviceName: String,
    override val stubClassName: String,
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = serviceName,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val defaultRewriteOptions: RewriteOptions = RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY

    /**
     * Wraps an already-fetched [originalBinder] without mutating `ServiceManager.sCache`.
     */
    fun wrapExistingBinder(originalBinder: IBinder): AppResult<IBinder> {
        val targetResult = serviceManagerHook.asInterface(serviceName, stubClassName, originalBinder)
        if (targetResult is AppResult.Failure) return targetResult
        val targetInterface = (targetResult as AppResult.Success).data
        val interfaces = collectProxyInterfaces(targetInterface)
        if (interfaces.isEmpty()) {
            return AppResult.Success(originalBinder)
        }
        return createWrappedBinder(originalBinder, targetInterface, interfaces)
    }

    private fun createWrappedBinder(
        originalBinder: IBinder,
        targetInterface: Any,
        interfaces: Array<Class<*>>,
    ): AppResult<IBinder> {
        val loader = targetInterface.javaClass.classLoader ?: javaClass.classLoader
        val dynamicInterface = Proxy.newProxyInstance(loader, interfaces) { proxy, method, args ->
            invokeOnTarget(targetInterface, proxy, method, args)
        }
        return serviceManagerHook.wrapBinder(serviceName, originalBinder, dynamicInterface)
    }

    private fun collectProxyInterfaces(target: Any): Array<Class<*>> {
        val collected = LinkedHashSet<Class<*>>()
        var current: Class<*>? = target.javaClass
        while (current != null && current != Any::class.java) {
            current.interfaces.forEach { collected.add(it) }
            current = current.superclass
        }
        return collected.toTypedArray()
    }
}
