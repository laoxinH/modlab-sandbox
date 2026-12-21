package com.modlab.sandbox.engine.binder.loopback

import android.os.BadParcelableException
import android.os.Binder
import android.os.IBinder
import android.os.NetworkOnMainThreadException
import android.os.Parcel
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderReflection
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Central process-wide loopback router invoked by the native `RegisterNatives(transactNative)`
 * trampoline whenever a transaction matches the configured interface descriptor filter.
 *
 * For each matched descriptor, [dispatchTransact] invokes the local generated `IXxx$Stub`
 * subclass's `onTransact(code, data, reply, flags)` so Android's own framework `Stub` performs
 * version-exact Parcel deserialization and reply serialization while delegating business logic
 * to the existing [AbstractBinderProxy] / [com.modlab.sandbox.engine.binder.TypeBasedArgRewriter].
 */
object BinderLoopbackDispatcher {
    private val endpoints = ConcurrentHashMap<String, LoopbackEndpoint>()
    private val autoEndpoints = ConcurrentHashMap<String, LoopbackEndpoint>()
    private val unhandledDescriptors = ConcurrentHashMap.newKeySet<String>()
    private val interceptedCalls = AtomicLong(0L)
    private val fallbackCalls = AtomicLong(0L)
    private val parcelableExceptions = AtomicLong(0L)

    @Volatile
    private var autoEndpointFactory: AutoLoopbackEndpointFactory? = null

    @Volatile
    private var diagnosticReporter: ((EngineError.Binder) -> Unit)? = null

    private val enteredFlag = object : ThreadLocal<BooleanArray>() {
        override fun initialValue(): BooleanArray = booleanArrayOf(false)
    }

    private val currentIncomingBinder = ThreadLocal<IBinder?>()

    private fun currentEnteredFlag(): BooleanArray =
        enteredFlag.get() ?: booleanArrayOf(false).also { enteredFlag.set(it) }

    /**
     * Optional factory used in Phase 2 to auto-create local `IXxx$Stub` loopback endpoints
     * backed by `GenericPackageRewriteProxy` for secondary Java AIDL services on first call.
     */
    fun interface AutoLoopbackEndpointFactory {
        fun create(descriptor: String, binder: IBinder): LoopbackEndpoint?
    }

    /** Single local `IXxx$Stub` loopback endpoint bound to one AIDL interface descriptor. */
    class LoopbackEndpoint(val serviceName: String, val descriptor: String, val stub: Binder)

    fun configureDiagnostics(reporter: ((EngineError.Binder) -> Unit)?) {
        diagnosticReporter = reporter
    }

    fun setAutoEndpointFactory(factory: AutoLoopbackEndpointFactory?) {
        autoEndpointFactory = factory
        autoEndpoints.clear()
        unhandledDescriptors.clear()
    }

    fun registerEndpoint(endpoint: LoopbackEndpoint) {
        endpoints[endpoint.descriptor] = endpoint
    }

    /**
     * Binds an existing [AbstractBinderProxy] to a local generated `IXxx$Stub` subclass without
     * mutating `ServiceManager.sCache` or exposing any JDK `Proxy` to guest code.
     */
    fun registerProxy(
        proxy: AbstractBinderProxy,
        stubClassName: String,
        passthroughGuard: NativePassthroughGuard,
    ): AppResult<String> {
        val descriptor = stubClassName.removeSuffix("\$Stub")
        return when (val stubClassResult = BinderReflection.findClass(stubClassName, proxy.serviceName)) {
            is AppResult.Failure -> stubClassResult

            is AppResult.Success -> bindAndRegisterEndpoint(
                proxy = proxy,
                descriptor = descriptor,
                stubClassName = stubClassName,
                stubClass = stubClassResult.data,
                passthroughGuard = passthroughGuard,
            )
        }
    }

    private fun bindAndRegisterEndpoint(
        proxy: AbstractBinderProxy,
        descriptor: String,
        stubClassName: String,
        stubClass: Class<*>,
        passthroughGuard: NativePassthroughGuard,
    ): AppResult<String> = when (val bindResult = proxy.bindLoopbackTarget(stubClassName, passthroughGuard)) {
        is AppResult.Failure -> bindResult

        is AppResult.Success -> when (
            val stubResult = StubSubclassFactory.instantiate(
                serviceName = proxy.serviceName,
                stubClass = stubClass,
                handler = proxy,
                onInterceptorEntered = { currentEnteredFlag()[0] = true },
            )
        ) {
            is AppResult.Failure -> stubResult

            is AppResult.Success -> {
                endpoints[descriptor] = LoopbackEndpoint(proxy.serviceName, descriptor, stubResult.data)
                AppResult.Success(descriptor)
            }
        }
    }

    fun registeredDescriptors(): Set<String> = endpoints.keys.toSet()

    fun isActive(): Boolean = endpoints.isNotEmpty() || autoEndpointFactory != null

    fun clear() {
        endpoints.clear()
        autoEndpoints.clear()
        unhandledDescriptors.clear()
        autoEndpointFactory = null
        diagnosticReporter = null
        interceptedCalls.set(0L)
        fallbackCalls.set(0L)
        parcelableExceptions.set(0L)
    }

    fun stats(): BinderLoopbackStats = BinderLoopbackStats(
        registeredEndpoints = endpoints.size,
        autoEndpoints = autoEndpoints.size,
        interceptedCalls = interceptedCalls.get(),
        fallbackCalls = fallbackCalls.get(),
        parcelableExceptions = parcelableExceptions.get(),
    )

    /**
     * JNI entry point called by `binder_transact_hook.cpp`.
     *
     * Returns `true` when the transaction (or its parcelable exception) was written into [reply]
     * and handled locally; returns `false` so native restores [data]/[reply] and falls back to
     * the original `BinderProxy.transactNative`.
     */
    @JvmStatic
    fun dispatchTransact(
        binder: IBinder,
        descriptor: String,
        code: Int,
        data: Parcel,
        reply: Parcel?,
        flags: Int,
    ): Boolean {
        val endpoint = resolveEndpoint(descriptor, binder) ?: run {
            fallbackCalls.incrementAndGet()
            return false
        }
        val previousBinder = currentIncomingBinder.get()
        currentIncomingBinder.set(binder)
        return try {
            invokeEndpoint(endpoint, code, data, reply, flags)
        } finally {
            if (previousBinder != null) {
                currentIncomingBinder.set(previousBinder)
            } else {
                currentIncomingBinder.remove()
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    internal fun invokeEndpoint(
        endpoint: LoopbackEndpoint,
        code: Int,
        data: Parcel,
        reply: Parcel?,
        flags: Int,
    ): Boolean {
        val flagHolder = currentEnteredFlag()
        val previousFlag = flagHolder[0]
        flagHolder[0] = false
        return try {
            val handled = invokeOnTransact(endpoint.stub, code, data, reply, flags)
            if (handled) {
                reply?.setDataPosition(0)
                interceptedCalls.incrementAndGet()
            } else {
                fallbackCalls.incrementAndGet()
            }
            handled
        } catch (thrown: Throwable) {
            handleLoopbackThrowable(
                endpoint = endpoint,
                code = code,
                reachedInterceptor = flagHolder[0],
                reply = reply,
                flags = flags,
                thrown = thrown,
            )
        } finally {
            flagHolder[0] = previousFlag
        }
    }

    private fun resolveEndpoint(descriptor: String, binder: IBinder): LoopbackEndpoint? {
        val existing = endpoints[descriptor] ?: autoEndpoints[descriptor]
        if (existing != null || descriptor in unhandledDescriptors) return existing
        val created = autoEndpointFactory?.create(descriptor, binder)
        if (created == null) {
            unhandledDescriptors.add(descriptor)
            return null
        }
        return autoEndpoints.putIfAbsent(descriptor, created) ?: created
    }

    private val onTransactMethod: java.lang.reflect.Method by lazy {
        Binder::class.java.getDeclaredMethod(
            "onTransact",
            Int::class.javaPrimitiveType,
            Parcel::class.java,
            Parcel::class.java,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
    }

    private fun invokeOnTransact(stub: Binder, code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = try {
        onTransactMethod.invoke(stub, code, data, reply, flags) as? Boolean ?: false
    } catch (ex: InvocationTargetException) {
        throw ex.targetException ?: ex
    }

    private fun handleLoopbackThrowable(
        endpoint: LoopbackEndpoint,
        code: Int,
        reachedInterceptor: Boolean,
        reply: Parcel?,
        flags: Int,
        thrown: Throwable,
    ): Boolean {
        val isOneway = (flags and IBinder.FLAG_ONEWAY) != 0
        if (reachedInterceptor && !isOneway && reply != null && writeParcelableException(reply, thrown)) {
            parcelableExceptions.incrementAndGet()
            interceptedCalls.incrementAndGet()
            return true
        }
        reportFallbackDiagnostic(endpoint, code, reachedInterceptor, thrown)
        fallbackCalls.incrementAndGet()
        return false
    }

    private fun writeParcelableException(reply: Parcel, thrown: Throwable): Boolean {
        val parcelable = unwrapParcelableException(thrown) ?: return false
        return runCatching {
            reply.setDataPosition(0)
            reply.writeException(parcelable)
            reply.setDataPosition(0)
            true
        }.getOrDefault(false)
    }

    private fun unwrapParcelableException(thrown: Throwable): Exception? = when {
        thrown is SecurityException ||
            thrown is BadParcelableException ||
            thrown is IllegalArgumentException ||
            thrown is NullPointerException ||
            thrown is IllegalStateException ||
            thrown is NetworkOnMainThreadException ||
            thrown is UnsupportedOperationException -> thrown

        thrown is Exception && thrown.javaClass.name == "android.os.ServiceSpecificException" -> thrown

        else -> null
    }

    private fun reportFallbackDiagnostic(
        endpoint: LoopbackEndpoint,
        code: Int,
        reachedInterceptor: Boolean,
        thrown: Throwable,
    ) {
        diagnosticReporter?.invoke(
            EngineError.Binder(
                serviceName = endpoint.serviceName,
                methodName = "onTransact#$code",
                code = BinderErrorCodes.INTERCEPTOR_FAILED,
                message = "Loopback fallback for ${endpoint.descriptor}#$code " +
                    "(reached=$reachedInterceptor): ${thrown.javaClass.simpleName}: ${thrown.message}",
                cause = thrown,
            ),
        )
    }

    internal fun createAutoEndpoint(
        descriptor: String,
        binder: IBinder,
        binderContext: BinderContext,
        passthroughGuard: NativePassthroughGuard,
    ): LoopbackEndpoint? {
        val stubClassName = "$descriptor\$Stub"
        val stubClass = (BinderReflection.findClass(stubClassName, descriptor) as? AppResult.Success)?.data
        val proxy = stubClass?.let {
            com.modlab.sandbox.engine.binder.proxies.GenericPackageRewriteProxy(
                serviceName = descriptor,
                stubClassName = stubClassName,
                binderContext = binderContext,
            )
        }
        val bound = proxy != null && proxy.bindPerInstanceAutoTarget(
            stubClass = stubClassName,
            initialBinder = binder,
            passthroughGuard = passthroughGuard,
            currentBinderProvider = { currentIncomingBinder.get() ?: binder },
        ) is AppResult.Success
        val stub = if (bound) {
            (
                StubSubclassFactory.instantiate(
                    serviceName = descriptor,
                    stubClass = requireNotNull(stubClass),
                    handler = requireNotNull(proxy),
                    onInterceptorEntered = { currentEnteredFlag()[0] = true },
                ) as? AppResult.Success
                )?.data
        } else {
            null
        }
        return stub?.let { LoopbackEndpoint(descriptor, descriptor, it) }
    }
}
