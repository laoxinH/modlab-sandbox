package com.modlab.sandbox.engine.binder.loopback

/**
 * Public bridge interface invoked by dynamically generated `IXxx$Stub` DEX subclasses.
 *
 * Kept public and retained by R8 so generated classes loaded via `InMemoryDexClassLoader`
 * can invoke [dispatch] across classloader boundaries without ART hooking.
 */
interface StubMethodBridge {
    fun dispatch(methodIndex: Int, args: Array<Any?>?): Any?
}

/**
 * Thread-local bypass guard used when forwarding an intercepted call to the real system
 * `IXxx$Stub$Proxy` so `BinderProxy.transactNative` passes straight through to the kernel.
 */
interface NativePassthroughGuard {
    fun <T> runPassthrough(block: () -> T): T

    companion object {
        val NO_OP: NativePassthroughGuard = object : NativePassthroughGuard {
            override fun <T> runPassthrough(block: () -> T): T = block()
        }
    }
}

/**
 * Rollout mode for the `RegisterNatives(transactNative)` + `IXxx$Stub` loopback architecture.
 */
enum class BinderLoopbackMode {
    /** Classic Java `ServiceManager` dynamic proxy path (`main` baseline). */
    DISABLED,

    /** Phase 1 closed-loop validation: Stub loopback on `package`, `appops`, `permissionmgr`. */
    PHASE1_CORE_SUBSET,

    /** Phase 2 full coverage: all system services via Stub loopback, zero `ServiceManager` JDK proxies. */
    FULL_SYSTEM_SERVICES,
}

/**
 * Immutable runtime diagnostics counters for the Stub loopback dispatcher.
 */
data class BinderLoopbackStats(
    val registeredEndpoints: Int = 0,
    val autoEndpoints: Int = 0,
    val interceptedCalls: Long = 0L,
    val fallbackCalls: Long = 0L,
    val parcelableExceptions: Long = 0L,
)

/**
 * Descriptor specification for a single AIDL method emitted into a generated `IXxx$Stub` subclass.
 */
internal data class StubMethodSpec(val name: String, val paramDescriptors: List<String>, val returnDescriptor: String)

/**
 * Full class specification consumed by [DexBytecodeWriter] to emit a valid DEX 035 subclass.
 */
internal data class StubClassSpec(
    val classDescriptor: String,
    val superDescriptor: String,
    val superInitParamDescriptor: String? = null,
    val bridgeFieldName: String = DEFAULT_BRIDGE_FIELD,
    val methods: List<StubMethodSpec>,
    val enforcePermissionMethods: List<String> = emptyList(),
) {
    companion object {
        const val DEFAULT_BRIDGE_FIELD = "modlabBridge"
        const val BRIDGE_TYPE_DESCRIPTOR = "Lcom/modlab/sandbox/engine/binder/loopback/StubMethodBridge;"
    }
}
