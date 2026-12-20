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

        val candidates = selectCandidateServices(mode, registry)
        val boundServices = LinkedHashSet<String>()
        val descriptors = LinkedHashSet<String>()

        candidates.forEach { serviceName ->
            val proxy = registry.getProxy(serviceName)
            val stubClass = proxy?.loopbackStubClassName
            if (proxy != null && stubClass != null) {
                val registered = BinderLoopbackDispatcher.registerProxy(proxy, stubClass, passthroughGuard)
                if (registered is AppResult.Success) {
                    boundServices.add(serviceName)
                    descriptors.add(registered.data)
                }
            }
        }

        val fullMode = mode == BinderLoopbackMode.FULL_SYSTEM_SERVICES
        if (fullMode) {
            BinderLoopbackDispatcher.setAutoEndpointFactory { descriptor, binder ->
                BinderLoopbackDispatcher.createAutoEndpoint(
                    descriptor = descriptor,
                    binder = binder,
                    binderContext = binderContext,
                    passthroughGuard = passthroughGuard,
                )
            }
        }

        return BinderLoopbackPlan(
            mode = mode,
            boundServices = boundServices,
            allowlistDescriptors = descriptors,
            denylistDescriptors = if (fullMode) DEFAULT_DENYLIST_DESCRIPTORS else emptySet(),
            interceptAllExceptDenylist = fullMode,
            skipServiceManagerFallback = fullMode,
        )
    }

    private fun selectCandidateServices(mode: BinderLoopbackMode, registry: BinderProxyRegistry): List<String> =
        when (mode) {
            BinderLoopbackMode.DISABLED -> emptyList()
            BinderLoopbackMode.PHASE1_CORE_SUBSET -> registry.registeredServiceNames().filter { it in PHASE1_SERVICES }
            BinderLoopbackMode.FULL_SYSTEM_SERVICES -> registry.registeredServiceNames()
        }
}
