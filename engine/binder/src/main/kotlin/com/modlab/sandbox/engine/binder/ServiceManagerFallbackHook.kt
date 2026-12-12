package com.modlab.sandbox.engine.binder

import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.proxies.GenericPackageRewriteProxy
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fallback hook on `android.os.ServiceManager.sServiceManager` that automatically wraps
 * secondary Java AIDL system services with [GenericPackageRewriteProxy] on first lookup.
 *
 * Strictly excludes low-level native/graphics/HAL binders (e.g. `SurfaceFlinger`, `gpu`,
 * `android.hardware.*`, `android.gui.*`) and services already owned by specialized proxies.
 */
class ServiceManagerFallbackHook(
    private val binderContext: BinderContext,
    private val dedicatedServices: Set<String>,
    private val serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val stubClassExists: (String, String) -> Boolean = { stubClass, svc ->
        BinderReflection.findClass(stubClass, svc) is AppResult.Success
    },
) {
    private val installed = AtomicBoolean(false)
    private val wrappedBinders = ConcurrentHashMap<String, IBinder>()

    fun isInstalled(): Boolean = installed.get()

    fun wrappedServiceCount(): Int = wrappedBinders.size

    fun install(): AppResult<Unit> {
        if (!installed.compareAndSet(false, true)) {
            return AppResult.Success(Unit)
        }
        val result = performInstall()
        if (result is AppResult.Failure) {
            installed.set(false)
        }
        return result
    }

    private fun performInstall(): AppResult<Unit> =
        when (val smClassResult = BinderReflection.findClass(SERVICE_MANAGER_CLASS, HOOK_SERVICE_NAME)) {
            is AppResult.Failure -> smClassResult

            is AppResult.Success -> when (val rawSmResult = resolveOriginalServiceManager(smClassResult.data)) {
                is AppResult.Failure -> rawSmResult

                is AppResult.Success -> {
                    sweepCachedServices(smClassResult.data)
                    installDynamicServiceManager(smClassResult.data, rawSmResult.data)
                }
            }
        }

    internal fun maybeWrapBinder(serviceName: String, originalBinder: IBinder): IBinder {
        wrappedBinders[serviceName]?.let { return it }
        val descriptor = runCatching { originalBinder.interfaceDescriptor }.getOrNull()
        val stubClassName = descriptor?.let { "$it\$Stub" }
        val eligible = stubClassName != null &&
            shouldAutoProxy(serviceName, descriptor, dedicatedServices) &&
            stubClassExists(stubClassName, serviceName)
        if (!eligible) {
            return originalBinder
        }
        val proxy = GenericPackageRewriteProxy(
            serviceName = serviceName,
            stubClassName = stubClassName,
            binderContext = binderContext,
            serviceManagerHook = serviceManagerHook,
        )
        return when (val wrapped = proxy.wrapExistingBinder(originalBinder)) {
            is AppResult.Success -> wrappedBinders.putIfAbsent(serviceName, wrapped.data) ?: wrapped.data
            is AppResult.Failure -> originalBinder
        }
    }

    private fun sweepCachedServices(smClass: Class<*>) {
        val cacheRes = BinderReflection.getFieldValue(null, smClass, "sCache", HOOK_SERVICE_NAME)
        val cache = (cacheRes as? AppResult.Success)?.data as? MutableMap<*, *> ?: return

        @Suppress("UNCHECKED_CAST")
        val typedCache = cache as MutableMap<String, IBinder>
        val serviceNames = mutableListOf<String>()
        for (name in typedCache.keys) {
            serviceNames.add(name)
        }
        for (name in serviceNames) {
            val binder = typedCache[name] ?: continue
            val wrapped = maybeWrapBinder(name, binder)
            if (wrapped !== binder) {
                typedCache[name] = wrapped
            }
        }
    }

    private fun resolveOriginalServiceManager(smClass: Class<*>): AppResult<Any> {
        val getMethodResult = BinderReflection.invokeMethod(
            target = null,
            clazz = smClass,
            methodName = "getIServiceManager",
            paramTypes = emptyArray(),
            args = emptyArray(),
            serviceName = HOOK_SERVICE_NAME,
        )
        val methodSm = (getMethodResult as? AppResult.Success)?.data
        if (methodSm != null) {
            return AppResult.Success(methodSm)
        }
        val fieldResult = BinderReflection.getFieldValue(null, smClass, "sServiceManager", HOOK_SERVICE_NAME)
        return when (fieldResult) {
            is AppResult.Failure -> fieldResult

            is AppResult.Success -> {
                val value = fieldResult.data
                if (value != null) {
                    AppResult.Success(value)
                } else {
                    AppResult.Failure(
                        binderContext.reportError(
                            serviceName = HOOK_SERVICE_NAME,
                            methodName = "install",
                            code = BinderErrorCodes.SERVICE_NOT_FOUND,
                            message = "ServiceManager.sServiceManager is null",
                        ),
                    )
                }
            }
        }
    }

    private fun installDynamicServiceManager(smClass: Class<*>, originalSm: Any): AppResult<Unit> {
        val interfaces = BinderReflection.collectAllInterfaces(originalSm.javaClass)
        if (interfaces.isEmpty()) {
            return AppResult.Failure(
                binderContext.reportError(
                    serviceName = HOOK_SERVICE_NAME,
                    methodName = "install",
                    code = BinderErrorCodes.PROXY_CREATION_FAILED,
                    message = "Original IServiceManager exposes no proxyable interfaces",
                ),
            )
        }
        val proxySm = Proxy.newProxyInstance(
            originalSm.javaClass.classLoader ?: javaClass.classLoader,
            interfaces,
            ServiceManagerInvocationHandler(originalSm),
        )
        return BinderReflection.setFieldValue(
            target = null,
            clazz = smClass,
            fieldName = "sServiceManager",
            value = proxySm,
            serviceName = HOOK_SERVICE_NAME,
        )
    }

    private inner class ServiceManagerInvocationHandler(private val delegate: Any) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
            val rawResult = try {
                if (args.isNullOrEmpty()) method.invoke(delegate) else method.invoke(delegate, *args)
            } catch (ex: InvocationTargetException) {
                throw ex.targetException ?: ex
            }
            val serviceName = args?.firstOrNull { it is String } as? String ?: return rawResult
            return when (method.name) {
                "getService", "checkService" ->
                    (rawResult as? IBinder)?.let { maybeWrapBinder(serviceName, it) } ?: rawResult

                "getService2", "checkService2" -> {
                    wrapServiceWithMetadata(serviceName, rawResult)
                    rawResult
                }

                else -> rawResult
            }
        }
    }

    private fun wrapServiceWithMetadata(serviceName: String, metadata: Any?) {
        if (metadata == null) return
        val fieldRes = BinderReflection.getFieldValue(metadata, metadata.javaClass, "service", serviceName)
        val binder = (fieldRes as? AppResult.Success)?.data as? IBinder ?: return
        val wrapped = maybeWrapBinder(serviceName, binder)
        if (wrapped !== binder) {
            BinderReflection.setFieldValue(metadata, metadata.javaClass, "service", wrapped, serviceName)
        }
    }

    companion object {
        private const val SERVICE_MANAGER_CLASS = "android.os.ServiceManager"
        private const val HOOK_SERVICE_NAME = "service_manager_fallback"

        private val EXCLUDED_SERVICES: Set<String> = setOf(
            "SurfaceFlinger",
            "SurfaceFlingerAIDL",
            "gpu",
            "graphicsstats",
            "media.audio_flinger",
            "media.player",
            "media.camera",
            "media.codec",
            "media.extractor",
            "media.metrics",
            "media.resource_manager",
            "sensorservice",
            "keystore",
            "android.security.keystore",
            "android.security.keystore2",
            "meminfo",
            "cpuinfo",
            "gfxinfo",
            "binder_calls_stats",
            "processinfo",
            "scheduling_policy",
            "thermalservice",
            "drm.drmManager",
            "incident",
            "stats",
            "tracing.proxy",
            "adbd",
            "vold",
            "storaged",
            "netd",
            "dnsresolver",
            "mdns",
            "webviewupdate",
            "input",
            "inputflinger",
            "display.qservice",
            "display",
        )

        private val EXCLUDED_DESCRIPTOR_PREFIXES: List<String> = listOf(
            "android.hardware.",
            "android.gui.",
            "android.frameworks.",
            "android.system.",
            "android.hidl.",
        )

        private val EXCLUDED_DESCRIPTORS: Set<String> = setOf(
            "android.os.IServiceManager",
            "android.media.IAudioFlinger",
            "android.os.IVold",
            "android.os.IStoraged",
            "android.ui.ISurfaceComposer",
        )

        fun shouldAutoProxy(serviceName: String, descriptor: String?, dedicatedServices: Set<String>): Boolean {
            if (serviceName.isBlank() || serviceName in dedicatedServices || serviceName in EXCLUDED_SERVICES) {
                return false
            }
            if (descriptor.isNullOrBlank() || descriptor in EXCLUDED_DESCRIPTORS) {
                return false
            }
            val isJavaFramework = descriptor.startsWith("android.") || descriptor.startsWith("com.android.")
            val isExcludedPrefix = EXCLUDED_DESCRIPTOR_PREFIXES.any { descriptor.startsWith(it) }
            return isJavaFramework && !isExcludedPrefix
        }
    }
}
