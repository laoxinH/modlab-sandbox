package com.modlab.sandbox.engine.binder.loopback

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderProxyRegistry
import com.modlab.sandbox.engine.binder.proxies.AppOpsManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PackageManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PermissionManagerProxy

/**
 * Result of binding eligible [BinderProxyRegistry] services to local `IXxx$Stub` loopback endpoints.
 */
data class BinderLoopbackPlan(
    val mode: BinderLoopbackMode,
    val boundServices: Set<String>,
    val allowlistDescriptors: Set<String>,
    val denylistDescriptors: Set<String>,
    val interceptAllExceptDenylist: Boolean,
    val skipServiceManagerFallback: Boolean,
) {
    companion object {
        val DISABLED = BinderLoopbackPlan(
            mode = BinderLoopbackMode.DISABLED,
            boundServices = emptySet(),
            allowlistDescriptors = emptySet(),
            denylistDescriptors = emptySet(),
            interceptAllExceptDenylist = false,
            skipServiceManagerFallback = false,
        )
    }
}

/**
 * Coordinates registering [BinderProxyRegistry] services into [BinderLoopbackDispatcher]
 * according to the active [BinderLoopbackMode].
 */
object BinderLoopbackInstaller {
    /** Phase 1 closed-loop validation subset: `package`, `appops`, `permissionmgr`. */
    val PHASE1_SERVICES: Set<String> = setOf(
        PackageManagerProxy.SERVICE_NAME,
        AppOpsManagerProxy.SERVICE_NAME,
        PermissionManagerProxy.SERVICE_NAME,
    )

    /**
     * Low-level native, graphics, HAL, and non-standard-AIDL descriptors that must bypass
     * Stub loopback in C++ with zero Kotlin callback overhead.
     */
    val DEFAULT_DENYLIST_DESCRIPTORS: Set<String> = setOf(
        "android.os.IServiceManager",
        "android.os.IMessenger",
        "android.app.IApplicationThread",
        "android.app.IServiceConnection",
        "android.content.IContentProvider",
        "android.content.IIntentReceiver",
        "android.ui.ISurfaceComposer",
        "android.media.IAudioFlinger",
        "android.media.IMediaPlayerService",
        "android.media.IMediaLogService",
        "android.media.IResourceManagerService",
        "android.view.IWindowSession",
        "android.view.IWindow",
        "android.view.IRemoteAnimationRunner",
        "android.view.accessibility.IAccessibilityInteractionConnection",
        "android.gui.",
        "android.hardware.",
        "android.frameworks.",
        "android.graphics.",
        "android.hidl.",
        "android.system.",
        "com.modlab.sandbox.",
        "com.google.android.gms.common.internal.IGmsServiceBroker",
        "vendor.",
    )

    /**
     * Standard Android secondary system services pre-bound with [GenericPackageRewriteProxy] in
     * exact-allowlist `FULL_SYSTEM_SERVICES` mode (avoiding unbounded runtime auto-DEX compilation
     * on arbitrary third-party/app-private Binders while still covering secondary framework services).
     */
    val SECONDARY_SYSTEM_SERVICES: List<String> = listOf(
        "account",
        "audio",
        "bluetooth_manager",
        "clipboard",
        "companiondevice",
        "credential",
        "device_identifiers",
        "device_policy",
        "display",
        "dropbox",
        "grammatical_inflection",
        "isms",
        "location",
        "media_projection",
        "media_router",
        "media_session",
        "network_management",
        "network_stats",
        "phone",
        "power",
        "role",
        "safety_center",
        "search",
        "sensor_privacy",
        "statusbar",
        "telecom",
        "telephony.registry",
        "trust",
        "usagestats",
        "vibrator_manager",
        "webviewupdate",
    )

    fun bindForMode(
        mode: BinderLoopbackMode,
        registry: BinderProxyRegistry,
        binderContext: BinderContext,
        passthroughGuard: NativePassthroughGuard,
    ): BinderLoopbackPlan {
        if (mode == BinderLoopbackMode.DISABLED) {
            BinderLoopbackDispatcher.clear()
            return BinderLoopbackPlan.DISABLED
        }
        BinderLoopbackDispatcher.clear()
        BinderLoopbackDispatcher.configureDiagnostics(binderContext.onDiagnostic)

        val fullMode = mode == BinderLoopbackMode.FULL_SYSTEM_SERVICES
        val resolvedCore = resolveCoreCandidates(selectCandidateServices(mode, registry), registry)
        val secondarySpecs = if (fullMode) {
            discoverSecondaryServices(resolvedCore.map { it.stubClassName }.toSet())
        } else {
            emptyList()
        }

        // Pre-compile all allowlisted core + secondary Stub subclasses into ONE merged DEX image.
        StubSubclassFactory.precompileBatch(resolvedCore.map { it.stubClass } + secondarySpecs.map { it.stubClass })

        val boundServices = LinkedHashSet<String>()
        val descriptors = LinkedHashSet<String>()
        registerCoreEndpoints(resolvedCore, passthroughGuard, boundServices, descriptors)
        registerSecondaryEndpoints(secondarySpecs, binderContext, passthroughGuard, descriptors)

        return BinderLoopbackPlan(
            mode = mode,
            boundServices = boundServices,
            allowlistDescriptors = descriptors,
            denylistDescriptors = emptySet(),
            interceptAllExceptDenylist = false,
            skipServiceManagerFallback = fullMode,
        )
    }

    private data class CoreServiceSpec(
        val proxy: com.modlab.sandbox.engine.binder.AbstractBinderProxy,
        val stubClassName: String,
        val stubClass: Class<*>,
    )

    private data class SecondaryServiceSpec(
        val serviceName: String,
        val descriptor: String,
        val binder: android.os.IBinder,
        val stubClass: Class<*>,
    )

    private fun resolveCoreCandidates(candidates: List<String>, registry: BinderProxyRegistry): List<CoreServiceSpec> =
        candidates.mapNotNull { serviceName ->
            val proxy = registry.getProxy(serviceName) ?: return@mapNotNull null
            val stubClassName = proxy.loopbackStubClassName ?: return@mapNotNull null
            val stubClass = (
                com.modlab.sandbox.engine.binder.BinderReflection.findClass(stubClassName, serviceName)
                    as? AppResult.Success
                )?.data ?: return@mapNotNull null
            CoreServiceSpec(proxy, stubClassName, stubClass)
        }

    private fun registerCoreEndpoints(
        resolvedCore: List<CoreServiceSpec>,
        passthroughGuard: NativePassthroughGuard,
        boundServices: MutableSet<String>,
        descriptors: MutableSet<String>,
    ) {
        resolvedCore.forEach { spec ->
            val registered = BinderLoopbackDispatcher.registerProxy(
                spec.proxy,
                spec.stubClassName,
                passthroughGuard,
            )
            if (registered is AppResult.Success) {
                boundServices.add(spec.proxy.serviceName)
                descriptors.add(registered.data)
            }
        }
    }

    private fun registerSecondaryEndpoints(
        secondarySpecs: List<SecondaryServiceSpec>,
        binderContext: BinderContext,
        passthroughGuard: NativePassthroughGuard,
        descriptors: MutableSet<String>,
    ) {
        secondarySpecs.forEach { spec ->
            val endpoint = BinderLoopbackDispatcher.createAutoEndpoint(
                descriptor = spec.descriptor,
                binder = spec.binder,
                binderContext = binderContext,
                passthroughGuard = passthroughGuard,
            )
            if (endpoint != null) {
                BinderLoopbackDispatcher.registerEndpoint(endpoint)
                descriptors.add(spec.descriptor)
            }
        }
    }

    private fun discoverSecondaryServices(coreStubClasses: Set<String>): List<SecondaryServiceSpec> {
        val seenDescriptors = HashSet<String>(coreStubClasses.map { it.removeSuffix("\$Stub") })
        return SECONDARY_SYSTEM_SERVICES.mapNotNull { serviceName ->
            resolveSecondaryServiceSpec(serviceName, seenDescriptors)
        }
    }

    private fun resolveSecondaryServiceSpec(
        serviceName: String,
        seenDescriptors: MutableSet<String>,
    ): SecondaryServiceSpec? {
        val binder = (
            com.modlab.sandbox.engine.binder.ServiceManagerHook.Default.getServiceBinder(serviceName)
                as? AppResult.Success
            )?.data
        val descriptor = binder?.let { runCatching { it.interfaceDescriptor }.getOrNull() }
            ?.takeIf { it.isNotBlank() && it !in DEFAULT_DENYLIST_DESCRIPTORS }
        val stubClass = if (descriptor != null && seenDescriptors.add(descriptor)) {
            (
                com.modlab.sandbox.engine.binder.BinderReflection.findClass("$descriptor\$Stub", serviceName)
                    as? AppResult.Success
                )?.data
        } else {
            null
        }
        return if (binder != null && descriptor != null && stubClass != null) {
            SecondaryServiceSpec(serviceName, descriptor, binder, stubClass)
        } else {
            null
        }
    }

    private fun selectCandidateServices(mode: BinderLoopbackMode, registry: BinderProxyRegistry): List<String> =
        when (mode) {
            BinderLoopbackMode.DISABLED -> emptyList()
            BinderLoopbackMode.PHASE1_CORE_SUBSET -> registry.registeredServiceNames().filter { it in PHASE1_SERVICES }
            BinderLoopbackMode.FULL_SYSTEM_SERVICES -> registry.registeredServiceNames()
        }
}
