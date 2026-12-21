package com.modlab.sandbox.engine.binder

import android.os.IBinder
import android.os.IInterface
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Abstraction over Android's `android.os.ServiceManager` lookup and `sCache` replacement.
 */
interface ServiceManagerHook {
    fun getServiceBinder(serviceName: String): AppResult<IBinder>

    fun checkServiceBinder(serviceName: String): AppResult<IBinder> = getServiceBinder(serviceName)

    fun listServices(): List<String> = emptyList()

    fun asInterface(serviceName: String, stubClassName: String, binder: IBinder): AppResult<Any>

    fun replaceService(serviceName: String, proxyBinder: IBinder): AppResult<IBinder?>

    fun wrapBinder(serviceName: String, originalBinder: IBinder, proxyInterface: Any): AppResult<IBinder>

    companion object {
        val Default: ServiceManagerHook = DefaultServiceManagerHook()
    }
}

/**
 * Android 15+ reflection-backed [ServiceManagerHook] operating on `android.os.ServiceManager.sCache`.
 */
class DefaultServiceManagerHook : ServiceManagerHook {
    override fun getServiceBinder(serviceName: String): AppResult<IBinder> =
        lookupServiceBinder(serviceName, methodName = "getService")

    override fun checkServiceBinder(serviceName: String): AppResult<IBinder> =
        lookupServiceBinder(serviceName, methodName = "checkService")

    override fun listServices(): List<String> {
        val smClass = (BinderReflection.findClass(SERVICE_MANAGER_CLASS, "service_manager") as? AppResult.Success)
            ?.data ?: return emptyList()
        val invokeResult = BinderReflection.invokeMethod(
            target = null,
            clazz = smClass,
            methodName = "listServices",
            paramTypes = emptyArray(),
            args = emptyArray(),
            serviceName = "service_manager",
        )
        val raw = (invokeResult as? AppResult.Success)?.data as? Array<*> ?: return emptyList()
        return raw.mapNotNull { entry -> (entry as? String)?.takeIf { it.isNotBlank() } }
    }

    private fun lookupServiceBinder(serviceName: String, methodName: String): AppResult<IBinder> {
        val smClassResult = BinderReflection.findClass(SERVICE_MANAGER_CLASS, serviceName)
        if (smClassResult is AppResult.Failure) return smClassResult
        val smClass = (smClassResult as AppResult.Success).data
        val invokeResult = BinderReflection.invokeMethod(
            target = null,
            clazz = smClass,
            methodName = methodName,
            paramTypes = arrayOf(String::class.java),
            args = arrayOf(serviceName),
            serviceName = serviceName,
        )
        return when (invokeResult) {
            is AppResult.Failure -> invokeResult

            is AppResult.Success -> {
                val binder = invokeResult.data as? IBinder
                if (binder != null) {
                    AppResult.Success(binder)
                } else {
                    AppResult.Failure(
                        EngineError.Binder(
                            serviceName = serviceName,
                            methodName = methodName,
                            code = BinderErrorCodes.SERVICE_NOT_FOUND,
                            message = "ServiceManager.$methodName($serviceName) returned null",
                        ),
                    )
                }
            }
        }
    }

    override fun asInterface(serviceName: String, stubClassName: String, binder: IBinder): AppResult<Any> {
        val stubClassResult = BinderReflection.findClass(stubClassName, serviceName)
        if (stubClassResult is AppResult.Failure) return stubClassResult
        val stubClass = (stubClassResult as AppResult.Success).data
        val invokeResult = BinderReflection.invokeMethod(
            target = null,
            clazz = stubClass,
            methodName = "asInterface",
            paramTypes = arrayOf(IBinder::class.java),
            args = arrayOf(binder),
            serviceName = serviceName,
        )
        return when (invokeResult) {
            is AppResult.Failure -> invokeResult

            is AppResult.Success -> {
                val serviceInterface = invokeResult.data
                if (serviceInterface != null) {
                    AppResult.Success(serviceInterface)
                } else {
                    AppResult.Failure(
                        EngineError.Binder(
                            serviceName = serviceName,
                            methodName = "asInterface",
                            code = BinderErrorCodes.PROXY_CREATION_FAILED,
                            message = "$stubClassName.asInterface returned null",
                            context = mapOf("stubClass" to stubClassName),
                        ),
                    )
                }
            }
        }
    }

    override fun replaceService(serviceName: String, proxyBinder: IBinder): AppResult<IBinder?> =
        when (val smClassResult = BinderReflection.findClass(SERVICE_MANAGER_CLASS, serviceName)) {
            is AppResult.Failure -> smClassResult
            is AppResult.Success -> replaceInServiceCache(smClassResult.data, serviceName, proxyBinder)
        }

    private fun replaceInServiceCache(
        smClass: Class<*>,
        serviceName: String,
        proxyBinder: IBinder,
    ): AppResult<IBinder?> =
        when (val cacheResult = BinderReflection.getFieldValue(null, smClass, "sCache", serviceName)) {
            is AppResult.Failure -> cacheResult

            is AppResult.Success -> {
                @Suppress("UNCHECKED_CAST")
                val cache = cacheResult.data as? MutableMap<String, IBinder>
                if (cache != null) {
                    AppResult.Success(cache.put(serviceName, proxyBinder))
                } else {
                    AppResult.Failure(
                        EngineError.Binder(
                            serviceName = serviceName,
                            methodName = "replaceService",
                            code = BinderErrorCodes.SERVICE_CACHE_HOOK_FAILED,
                            message = "ServiceManager.sCache is null or not a MutableMap",
                        ),
                    )
                }
            }
        }

    override fun wrapBinder(serviceName: String, originalBinder: IBinder, proxyInterface: Any): AppResult<IBinder> {
        if (proxyInterface !is IInterface) {
            return AppResult.Failure(
                EngineError.Binder(
                    serviceName = serviceName,
                    methodName = "wrapBinder",
                    code = BinderErrorCodes.PROXY_CREATION_FAILED,
                    message = "Proxy interface does not implement android.os.IInterface",
                ),
            )
        }
        return try {
            val handler = BinderLocalInterfaceHandler(originalBinder, proxyInterface)
            val proxy = Proxy.newProxyInstance(
                originalBinder.javaClass.classLoader ?: IBinder::class.java.classLoader,
                arrayOf(IBinder::class.java),
                handler,
            ) as IBinder
            AppResult.Success(proxy)
        } catch (ex: Exception) {
            AppResult.Failure(
                EngineError.Binder(
                    serviceName = serviceName,
                    methodName = "wrapBinder",
                    code = BinderErrorCodes.PROXY_CREATION_FAILED,
                    message = "Failed wrapping IBinder for $serviceName",
                    cause = ex,
                ),
            )
        }
    }

    private class BinderLocalInterfaceHandler(
        private val originalBinder: IBinder,
        private val proxyInterface: IInterface,
    ) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
            if (method.name == "queryLocalInterface") {
                return proxyInterface
            }
            return try {
                if (args.isNullOrEmpty()) {
                    method.invoke(originalBinder)
                } else {
                    method.invoke(originalBinder, *args)
                }
            } catch (ex: InvocationTargetException) {
                throw ex.targetException ?: ex
            }
        }
    }

    companion object {
        private const val SERVICE_MANAGER_CLASS = "android.os.ServiceManager"
    }
}
