package com.modlab.sandbox.engine.xposed

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

internal class MethodInvokerImpl(private val method: Method, private val dispatcher: XposedChainDispatcher) :
    XposedInterface.Invoker<MethodInvokerImpl, Method> {
    @Volatile
    private var invokerType: XposedInterface.Invoker.Type = XposedInterface.Invoker.Type.ORIGIN

    override fun setType(type: XposedInterface.Invoker.Type): MethodInvokerImpl {
        invokerType = type
        return this
    }

    override fun invoke(thisObject: Any?, vararg args: Any?): Any? = dispatchInvocation(thisObject, args)

    override fun invokeSpecial(thisObject: Any, vararg args: Any?): Any? = dispatchInvocation(thisObject, args)

    @Suppress("TooGenericExceptionCaught")
    private fun dispatchInvocation(thisObject: Any?, args: Array<out Any?>): Any? {
        val rawArgs = Array<Any?>(args.size) { index -> args[index] }
        return try {
            when (val type = invokerType) {
                is XposedInterface.Invoker.Type.Origin -> dispatcher.invokeOriginal(method, thisObject, rawArgs)

                is XposedInterface.Invoker.Type.Chain ->
                    dispatcher.invokeChain(method, thisObject, rawArgs, type.maxPriority())

                else -> dispatcher.invokeOriginal(method, thisObject, rawArgs)
            }
        } catch (t: Throwable) {
            throw when (t) {
                is IllegalAccessException,
                is IllegalArgumentException,
                -> t

                else -> InvocationTargetException(t)
            }
        }
    }
}

internal class CtorInvokerImpl<T>(
    private val constructor: Constructor<T>,
    private val dispatcher: XposedChainDispatcher,
) : XposedInterface.CtorInvoker<T> {
    @Volatile
    private var invokerType: XposedInterface.Invoker.Type = XposedInterface.Invoker.Type.ORIGIN

    override fun setType(type: XposedInterface.Invoker.Type): XposedInterface.CtorInvoker<T> {
        invokerType = type
        return this
    }

    override fun invoke(thisObject: Any?, vararg args: Any?): Any? = newInstance(*args)

    override fun invokeSpecial(thisObject: Any, vararg args: Any?): Any? = newInstance(*args)

    @Suppress("UNCHECKED_CAST", "TooGenericExceptionCaught")
    override fun newInstance(vararg args: Any?): T & Any {
        val rawArgs = Array<Any?>(args.size) { index -> args[index] }
        return try {
            val created = when (val type = invokerType) {
                is XposedInterface.Invoker.Type.Origin -> dispatcher.invokeOriginal(constructor, null, rawArgs)

                is XposedInterface.Invoker.Type.Chain ->
                    dispatcher.invokeChain(constructor, null, rawArgs, type.maxPriority())

                else -> dispatcher.invokeOriginal(constructor, null, rawArgs)
            }
            requireNotNull(created) as (T & Any)
        } catch (t: Throwable) {
            throw when (t) {
                is IllegalAccessException,
                is IllegalArgumentException,
                is InstantiationException,
                -> t

                else -> InvocationTargetException(t)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <U : Any?> newInstanceSpecial(subClass: Class<U>, vararg args: Any?): U & Any {
        val ctor = subClass.getDeclaredConstructor(*constructor.parameterTypes)
        ctor.isAccessible = true
        return requireNotNull(ctor.newInstance(*args)) as (U & Any)
    }
}
