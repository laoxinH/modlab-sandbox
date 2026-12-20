package com.modlab.sandbox.engine.binder

import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Base class for version-resilient JDK dynamic Binder proxies targeting Android 15-17+.
 *
 * Subclasses declare [serviceName] (and [stubClassName] for standard `ServiceManager` services)
 * and register type-based [MethodInterceptor]s without hardcoding parameter indices.
 */
abstract class AbstractBinderProxy(
    val serviceName: String,
    protected val binderContext: BinderContext,
    protected val serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : InvocationHandler {
    protected open val stubClassName: String? = null
    protected open val defaultRewriteOptions: RewriteOptions = RewriteOptions.DEFAULT

    private val interceptors = ConcurrentHashMap<String, MethodInterceptor>()
    private val invocationCounter = AtomicLong(0L)
    private val errorCounter = AtomicLong(0L)
    private val stateRef = AtomicReference(BinderProxyState.PENDING)
    private val lastErrorRef = AtomicReference<EngineError.Binder?>(null)

    @Volatile
    protected var targetObject: Any? = null
        private set

    @Volatile
    var proxyInstance: Any? = null
        protected set

    val state: BinderProxyState
        get() = stateRef.get()

    val isInstalled: Boolean
        get() = state == BinderProxyState.INSTALLED || state == BinderProxyState.DEGRADED

    protected fun registerInterceptor(methodName: String, interceptor: MethodInterceptor) {
        interceptors[methodName] = interceptor
    }

    protected fun registerInterceptors(vararg methodNames: String, interceptor: MethodInterceptor) {
        for (name in methodNames) {
            interceptors[name] = interceptor
        }
    }

    val registeredMethodNames: Set<String>
        get() = interceptors.keys.toSet()

    /**
     * Installs this proxy into `ServiceManager.sCache` (or a service-specific hook point).
     */
    open fun install(): BinderHookResult {
        val stubClass = stubClassName
        if (stubClass == null) {
            return recordFailure(
                binderContext.reportError(
                    serviceName = serviceName,
                    methodName = "install",
                    code = BinderErrorCodes.PROXY_INSTALL_FAILED,
                    message = "No stubClassName configured for standard ServiceManager installation",
                ),
            )
        }
        return when (val installed = installStandardService(stubClass)) {
            is AppResult.Failure -> failFromResult(installed)

            is AppResult.Success -> {
                val (dynamicProxy, proxyBinder) = installed.data
                proxyInstance = dynamicProxy
                val postHookWarning = onPostInstall(dynamicProxy, proxyBinder)
                if (postHookWarning == null) markInstalled() else markDegraded(postHookWarning)
            }
        }
    }

    private fun installStandardService(stubClass: String): AppResult<Pair<Any, IBinder>> =
        serviceManagerHook.getServiceBinder(serviceName)
            .then { binder -> resolveAndCreateProxy(stubClass, binder) }
            .then { (binder, proxy) -> wrapAndRegisterBinder(binder, proxy) }

    private fun resolveAndCreateProxy(stubClass: String, originalBinder: IBinder): AppResult<Pair<IBinder, Any>> =
        serviceManagerHook
            .asInterface(serviceName, stubClass, originalBinder)
            .then { originalInterface -> createProxyForTarget(originalInterface) }
            .then { dynamicProxy -> AppResult.Success(originalBinder to dynamicProxy) }

    private fun wrapAndRegisterBinder(originalBinder: IBinder, dynamicProxy: Any): AppResult<Pair<Any, IBinder>> =
        serviceManagerHook
            .wrapBinder(serviceName, originalBinder, dynamicProxy)
            .then { proxyBinder ->
                serviceManagerHook.replaceService(serviceName, proxyBinder)
                    .then { AppResult.Success(dynamicProxy to proxyBinder) }
            }

    private inline fun <T, R> AppResult<T>.then(transform: (T) -> AppResult<R>): AppResult<R> = when (this) {
        is AppResult.Success -> transform(data)
        is AppResult.Failure -> this
    }

    internal val loopbackStubClassName: String?
        get() = stubClassName

    internal val loopbackServiceManagerHook: ServiceManagerHook
        get() = serviceManagerHook

    internal fun attachLoopbackTarget(target: Any) {
        targetObject = target
        markInstalled()
    }

    /**
     * Wraps [target] in a JDK dynamic proxy dispatched through this [AbstractBinderProxy].
     */
    fun createProxyForTarget(target: Any): AppResult<Any> {
        val interfaces = BinderReflection.collectAllInterfaces(target.javaClass)
        if (interfaces.isEmpty()) {
            val error = EngineError.Binder(
                serviceName = serviceName,
                methodName = "createProxyForTarget",
                code = BinderErrorCodes.PROXY_CREATION_FAILED,
                message = "Target ${target.javaClass.name} implements no interfaces for JDK dynamic proxy",
            )
            return AppResult.Failure(error)
        }
        return try {
            targetObject = target
            val created = Proxy.newProxyInstance(
                target.javaClass.classLoader ?: javaClass.classLoader,
                interfaces,
                this,
            )
            proxyInstance = created
            AppResult.Success(created)
        } catch (ex: Exception) {
            AppResult.Failure(
                EngineError.Binder(
                    serviceName = serviceName,
                    methodName = "createProxyForTarget",
                    code = BinderErrorCodes.PROXY_CREATION_FAILED,
                    message = "Failed creating JDK dynamic proxy for $serviceName",
                    cause = ex,
                ),
            )
        }
    }

    override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
        if (method.declaringClass == Any::class.java) {
            return handleObjectMethod(proxy, method, args)
        }
        val currentTarget = targetObject ?: run {
            recordInvocationError(
                methodName = method.name,
                code = BinderErrorCodes.INTERCEPTOR_FAILED,
                message = "Binder target is null during invocation of $serviceName.${method.name}",
                cause = null,
            )
            return defaultValueForType(method.returnType)
        }
        return invokeOnTarget(currentTarget, proxy, method, args)
    }

    protected fun invokeOnTarget(target: Any, proxy: Any, method: Method, args: Array<Any?>?): Any? {
        if (method.declaringClass == Any::class.java) {
            return handleObjectMethod(proxy, method, args)
        }
        invocationCounter.incrementAndGet()
        val invocation = InvocationContext(
            serviceName = serviceName,
            method = method,
            target = target,
            args = args ?: emptyArray(),
            binderContext = binderContext,
        )
        return dispatchInvocation(invocation)
    }

    protected open fun onUnmatchedMethod(invocation: InvocationContext): Any? {
        invocation.rewriteArgs(defaultRewriteOptions)
        return invocation.proceed()
    }

    /**
     * Optional secondary cache refresh after replacing `ServiceManager.sCache` (e.g. clearing a static singleton).
     * Returning an [EngineError.Binder] marks this proxy [BinderHookResult.Degraded] without failing installation.
     */
    protected open fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? = null

    protected fun markInstalled(): BinderHookResult.Installed {
        stateRef.set(BinderProxyState.INSTALLED)
        return BinderHookResult.Installed(serviceName)
    }

    protected fun markDegraded(error: EngineError.Binder): BinderHookResult.Degraded {
        errorCounter.incrementAndGet()
        lastErrorRef.set(error)
        stateRef.set(BinderProxyState.DEGRADED)
        return BinderHookResult.Degraded(serviceName, error)
    }

    protected fun recordFailure(error: EngineError.Binder): BinderHookResult.Failed {
        errorCounter.incrementAndGet()
        lastErrorRef.set(error)
        stateRef.set(BinderProxyState.FAILED)
        return BinderHookResult.Failed(serviceName, error)
    }

    protected fun failFromResult(failure: AppResult.Failure): BinderHookResult.Failed {
        val binderError = failure.error as? EngineError.Binder ?: EngineError.Binder(
            serviceName = serviceName,
            methodName = "install",
            code = failure.error.code,
            message = failure.error.message,
            cause = failure.error.cause,
            context = failure.error.context,
        )
        binderContext.onDiagnostic(binderError)
        return recordFailure(binderError)
    }

    protected fun recordInvocationError(
        methodName: String,
        code: String,
        message: String,
        cause: Throwable?,
    ): EngineError.Binder {
        errorCounter.incrementAndGet()
        val error = binderContext.reportError(
            serviceName = serviceName,
            methodName = methodName,
            code = code,
            message = message,
            cause = cause,
        )
        lastErrorRef.set(error)
        return error
    }

    fun snapshot(): ServiceProxySnapshot = ServiceProxySnapshot(
        serviceName = serviceName,
        state = stateRef.get(),
        invocationCount = invocationCounter.get(),
        errorCount = errorCounter.get(),
        lastError = lastErrorRef.get(),
    )

    private fun dispatchInvocation(invocation: InvocationContext): Any? {
        val interceptor = interceptors[invocation.method.name]
        return try {
            if (interceptor != null) {
                interceptor.intercept(invocation)
            } else {
                onUnmatchedMethod(invocation)
            }
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "SecurityException in $serviceName.${invocation.method.name}: ${ex.message}",
                cause = ex,
            )
            throw ex
        } catch (ex: Exception) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.INTERCEPTOR_FAILED,
                message = "Binder invocation failed for $serviceName.${invocation.method.name}: ${ex.message}",
                cause = ex,
            )
            throw ex
        }
    }

    private fun handleObjectMethod(proxy: Any, method: Method, args: Array<Any?>?): Any? = when (method.name) {
        "equals" -> proxy === args?.firstOrNull()
        "hashCode" -> System.identityHashCode(proxy)
        "toString" -> "${javaClass.simpleName}(service=$serviceName, state=$state)"
        else -> null
    }
}

internal fun defaultValueForType(returnType: Class<*>): Any? = when (returnType) {
    Boolean::class.javaPrimitiveType -> false
    Byte::class.javaPrimitiveType -> 0.toByte()
    Short::class.javaPrimitiveType -> 0.toShort()
    Int::class.javaPrimitiveType -> 0
    Long::class.javaPrimitiveType -> 0L
    Float::class.javaPrimitiveType -> 0f
    Double::class.javaPrimitiveType -> 0.0
    Char::class.javaPrimitiveType -> '\u0000'
    else -> null
}
