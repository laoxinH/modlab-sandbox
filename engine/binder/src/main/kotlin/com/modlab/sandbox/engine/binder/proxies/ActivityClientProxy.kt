package com.modlab.sandbox.engine.binder.proxies

import android.app.ActivityManager
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderHookResult
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * Callback interface notifying `engine:sandbox` of guest activity lifecycle signals via `IActivityClientController`.
 */
interface ActivityClientLifecycleListener {
    fun onActivityResumed(token: IBinder) = Unit

    fun onActivityPaused(token: IBinder) = Unit

    fun onActivityStopped(token: IBinder) = Unit

    fun onActivityDestroyed(token: IBinder) = Unit

    fun onFinishActivity(token: IBinder) = Unit
}

/**
 * Hook adapter abstracting `android.app.ActivityClient.INTERFACE_SINGLETON` access for testability.
 */
interface ActivityClientSingletonAdapter {
    fun getController(): AppResult<Any>

    fun replaceController(proxyController: Any): AppResult<Unit>
}

internal object DefaultActivityClientSingletonAdapter : ActivityClientSingletonAdapter {
    override fun getController(): AppResult<Any> {
        val singletonResult = resolveSingleton()
        if (singletonResult is AppResult.Failure) return singletonResult
        val singleton = (singletonResult as AppResult.Success).data
        val getResult = BinderReflection.invokeMethod(
            target = singleton,
            clazz = singleton.javaClass,
            methodName = "get",
            paramTypes = emptyArray(),
            args = emptyArray(),
            serviceName = ActivityClientProxy.SERVICE_NAME,
        )
        return when (getResult) {
            is AppResult.Failure -> getResult

            is AppResult.Success -> {
                val controller = getResult.data
                if (controller != null) {
                    AppResult.Success(controller)
                } else {
                    AppResult.Failure(
                        EngineError.Binder(
                            serviceName = ActivityClientProxy.SERVICE_NAME,
                            methodName = "get",
                            code = BinderErrorCodes.SERVICE_NOT_FOUND,
                            message = "ActivityClient.INTERFACE_SINGLETON.get() returned null",
                        ),
                    )
                }
            }
        }
    }

    override fun replaceController(proxyController: Any): AppResult<Unit> {
        val singletonResult = resolveSingleton()
        if (singletonResult is AppResult.Failure) return singletonResult
        val singleton = (singletonResult as AppResult.Success).data
        return BinderReflection.setFieldValue(
            target = singleton,
            clazz = singleton.javaClass,
            fieldName = "mInstance",
            value = proxyController,
            serviceName = ActivityClientProxy.SERVICE_NAME,
        )
    }

    private fun resolveSingleton(): AppResult<Any> {
        val acClassResult = BinderReflection.findClass(ACTIVITY_CLIENT_CLASS, ActivityClientProxy.SERVICE_NAME)
        if (acClassResult is AppResult.Failure) return acClassResult
        val acClass = (acClassResult as AppResult.Success).data
        val singletonResult = BinderReflection.getFieldValue(
            target = null,
            clazz = acClass,
            fieldName = "INTERFACE_SINGLETON",
            serviceName = ActivityClientProxy.SERVICE_NAME,
        )
        return when (singletonResult) {
            is AppResult.Failure -> singletonResult

            is AppResult.Success -> {
                val singleton = singletonResult.data
                if (singleton != null) {
                    AppResult.Success(singleton)
                } else {
                    AppResult.Failure(
                        EngineError.Binder(
                            serviceName = ActivityClientProxy.SERVICE_NAME,
                            methodName = "INTERFACE_SINGLETON",
                            code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                            message = "ActivityClient.INTERFACE_SINGLETON is null",
                        ),
                    )
                }
            }
        }
    }

    private const val ACTIVITY_CLIENT_CLASS = "android.app.ActivityClient"
}

/**
 * Proxy for `ActivityClient.INTERFACE_SINGLETON` (`IActivityClientController`) targeting Android 15-17+.
 */
class ActivityClientProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val singletonAdapter: ActivityClientSingletonAdapter = DefaultActivityClientSingletonAdapter,
    private val lifecycleListener: ActivityClientLifecycleListener? = null,
    private val taskDescriptionProtector: TaskDescriptionProtector? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    internal fun resolveOriginalController(): AppResult<Any> = singletonAdapter.getController()

    init {
        registerInterceptor("activityResumed") {
            interceptLifecycle(it) { listener, token -> listener.onActivityResumed(token) }
        }
        registerInterceptor("activityPaused") {
            interceptLifecycle(it) { listener, token -> listener.onActivityPaused(token) }
        }
        registerInterceptor("activityStopped") {
            interceptLifecycle(it) { listener, token -> listener.onActivityStopped(token) }
        }
        registerInterceptor("activityDestroyed") {
            interceptLifecycle(it) { listener, token -> listener.onActivityDestroyed(token) }
        }
        registerInterceptor("finishActivity") {
            interceptLifecycle(it) { listener, token -> listener.onFinishActivity(token) }
        }
        registerInterceptor("setTaskDescription", MethodInterceptor { interceptSetTaskDescription(it) })
        registerInterceptors(
            "getTaskForActivity",
            "moveActivityTaskToBack",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    private fun interceptSetTaskDescription(invocation: InvocationContext): Any? {
        val protector = taskDescriptionProtector
        if (protector != null) {
            for (index in invocation.args.indices) {
                val td = invocation.args[index] as? ActivityManager.TaskDescription ?: continue
                val protectedTd = protector.protect(td)
                if (protectedTd != null) {
                    invocation.args[index] = protectedTd
                }
            }
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    override fun install(): BinderHookResult {
        val controllerResult = singletonAdapter.getController()
        if (controllerResult is AppResult.Failure) return failFromResult(controllerResult)
        val originalController = (controllerResult as AppResult.Success).data

        val proxyResult = createProxyForTarget(originalController)
        if (proxyResult is AppResult.Failure) return failFromResult(proxyResult)
        val dynamicProxy = (proxyResult as AppResult.Success).data

        val replaceResult = singletonAdapter.replaceController(dynamicProxy)
        return when (replaceResult) {
            is AppResult.Failure -> failFromResult(replaceResult)

            is AppResult.Success -> {
                proxyInstance = dynamicProxy
                markInstalled()
            }
        }
    }

    private fun interceptLifecycle(
        invocation: InvocationContext,
        notify: (ActivityClientLifecycleListener, IBinder) -> Unit,
    ): Any? {
        val listener = lifecycleListener
        val token = invocation.firstArgOfType(IBinder::class.java)
        if (listener != null && token != null) {
            notify(listener, token)
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    companion object {
        const val SERVICE_NAME = "activity_client"
        const val STUB_CLASS = "android.app.IActivityClientController\$Stub"
    }
}
