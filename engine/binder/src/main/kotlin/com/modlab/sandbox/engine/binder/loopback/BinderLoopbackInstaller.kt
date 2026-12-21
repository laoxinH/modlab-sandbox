package com.modlab.sandbox.engine.binder.loopback

import android.os.Binder
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderProxyRegistry
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import com.modlab.sandbox.engine.binder.proxies.AppOpsManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PackageManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PermissionManagerProxy
import java.io.File
import java.lang.reflect.Modifier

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
        "android.media.IMediaCodecService",
        "android.media.IMediaExtractorService",
        "android.media.IResourceManagerService",
        "android.net.INetd",
        "android.os.IBatteryPropertiesRegistrar",
        "android.os.IIncidentCompanion",
        "android.os.IIncidentManager",
        "android.os.IProcessInfoService",
        "android.os.IStatsCompanionService",
        "android.os.IStoraged",
        "android.os.ISystemUpdateManager",
        "android.os.IThermalService",
        "android.os.IUpdateEngine",
        "android.os.IVold",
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

    private val EXCLUDED_SERVICE_NAME_PREFIXES: List<String> = listOf(
        "android.hardware.",
        "android.frameworks.",
        "android.system.",
        "android.security.",
        "vendor.",
        "SurfaceFlinger",
        "gpu",
        "drm.",
        "media.audio_flinger",
        "media.camera",
        "media.codec",
        "media.extractor",
        "media.log",
        "media.metrics",
        "media.player",
        "media.resource_manager",
        "media.swcodec",
        "sensorservice",
        "vold",
        "installd",
        "storaged",
        "netd",
        "dnsresolver",
        "apexservice",
        "keystore",
        "gatekeeper",
        "incident",
        "perfetto",
        "tombstoned",
        "stats",
        "meminfo",
        "cpuinfo",
        "gfxinfo",
        "dbinfo",
        "procstats",
        "batterystats",
        "binder_calls_stats",
        "thermalservice",
    )

    /**
     * Fallback standard Android secondary system services used when `ServiceManager.listServices()`
     * is unavailable or restricted, and merged with dynamically discovered services so standard
     * framework services are never missed.
     */
    val SECONDARY_SYSTEM_SERVICES: List<String> = listOf(
        "account",
        "audio",
        "backup",
        "bluetooth_manager",
        "clipboard",
        "companiondevice",
        "credential",
        "device_identifiers",
        "device_policy",
        "display",
        "dropbox",
        "grammatical_inflection",
        "imms",
        "iphonesubinfo",
        "isms",
        "isub",
        "location",
        "media_projection",
        "media_router",
        "media_session",
        "network_management",
        "network_stats",
        "phone",
        "power",
        "restrictions",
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
        dexCacheDir: File? = null,
        serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    ): BinderLoopbackPlan {
        if (mode == BinderLoopbackMode.DISABLED) {
            BinderLoopbackDispatcher.clear()
            return BinderLoopbackPlan.DISABLED
        }
        BinderLoopbackDispatcher.clear()
        BinderLoopbackDispatcher.configureDiagnostics(binderContext.onDiagnostic)
        StubSubclassFactory.configureDexCacheDir(dexCacheDir)

        val fullMode = mode == BinderLoopbackMode.FULL_SYSTEM_SERVICES
        val resolvedCore = resolveCoreCandidates(selectCandidateServices(mode, registry), registry)
        val secondarySpecs = if (fullMode) {
            discoverSecondaryServices(
                coreStubClasses = resolvedCore.map { it.stubClassName }.toSet(),
                serviceManagerHook = serviceManagerHook,
            )
        } else {
            emptyList()
        }

        // Pre-compile all allowlisted core + secondary Stub subclasses into ONE merged read-only DEX.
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

    internal fun isDescriptorDenied(descriptor: String): Boolean = DEFAULT_DENYLIST_DESCRIPTORS.any { entry ->
        if (entry.endsWith(".")) descriptor.startsWith(entry) else descriptor == entry
    }

    internal fun isServiceNameCandidate(serviceName: String): Boolean = serviceName.isNotBlank() &&
        '/' !in serviceName &&
        EXCLUDED_SERVICE_NAME_PREFIXES.none { prefix -> serviceName.startsWith(prefix) }

    internal fun collectCandidateSecondaryNames(listedServices: List<String>): List<String> =
        (listedServices + SECONDARY_SYSTEM_SERVICES)
            .asSequence()
            .filter(::isServiceNameCandidate)
            .distinct()
            .sorted()
            .toList()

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

    private fun discoverSecondaryServices(
        coreStubClasses: Set<String>,
        serviceManagerHook: ServiceManagerHook,
    ): List<SecondaryServiceSpec> {
        val seenDescriptors = HashSet<String>(coreStubClasses.map { it.removeSuffix("\$Stub") })
        val candidateNames = collectCandidateSecondaryNames(serviceManagerHook.listServices())
        return candidateNames
            .mapNotNull { serviceName -> resolveSecondaryServiceSpec(serviceName, seenDescriptors, serviceManagerHook) }
            .sortedBy { it.descriptor }
    }

    private fun resolveSecondaryServiceSpec(
        serviceName: String,
        seenDescriptors: MutableSet<String>,
        serviceManagerHook: ServiceManagerHook,
    ): SecondaryServiceSpec? {
        val binder = (serviceManagerHook.checkServiceBinder(serviceName) as? AppResult.Success)?.data
        val descriptor = binder?.let { runCatching { it.interfaceDescriptor }.getOrNull() }
            ?.takeIf { it.isNotBlank() && !isDescriptorDenied(it) }
        val stubClass = if (descriptor != null && seenDescriptors.add(descriptor)) {
            findBootclasspathStubClass(descriptor)
        } else {
            null
        }
        return if (binder != null && descriptor != null && stubClass != null) {
            SecondaryServiceSpec(serviceName, descriptor, binder, stubClass)
        } else {
            null
        }
    }

    private fun findBootclasspathStubClass(descriptor: String): Class<*>? = runCatching {
        val clazz = Class.forName("$descriptor\$Stub", false, null)
        clazz.takeIf { Modifier.isAbstract(it.modifiers) && Binder::class.java.isAssignableFrom(it) }
    }.getOrNull()

    private fun selectCandidateServices(mode: BinderLoopbackMode, registry: BinderProxyRegistry): List<String> =
        when (mode) {
            BinderLoopbackMode.DISABLED -> emptyList()
            BinderLoopbackMode.PHASE1_CORE_SUBSET -> registry.registeredServiceNames().filter { it in PHASE1_SERVICES }
            BinderLoopbackMode.FULL_SYSTEM_SERVICES -> registry.registeredServiceNames()
        }
}
