package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.ActivityLaunchCallback
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderHookResult
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.binder.BinderProxyDelegates
import com.modlab.sandbox.engine.binder.BinderProxyRegistry
import com.modlab.sandbox.engine.binder.LaunchActivityEvent
import com.modlab.sandbox.engine.binder.LaunchActivityResolution
import com.modlab.sandbox.engine.binder.ServiceManagerFallbackHook
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import com.modlab.sandbox.engine.binder.proxies.ActivityServiceIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ActivityStartIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerProxy
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.SandboxVirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentQuery
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Step 3 implementation: installs all ~15 core SystemService Binder proxies via [BinderProxyRegistry]
 * and attaches the [ActivityThreadHandlerProxy] callback to rewrite `LaunchActivityItem` stub intents.
 */
class DefaultBinderProxyBootstrapStep(
    private val packageStore: VirtualPackageStore,
    private val componentResolver: VirtualComponentResolver,
    private val intentRewriter: StubIntentRewriter,
    private val handlerHolder: SharedActivityThreadHandlerHolder = SharedActivityThreadHandlerHolder(),
    private val serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val logger: ModLabLogger = NoOpModLabLogger,
) : BinderProxyBootstrapStep {
    private val guestAppReady = AtomicBoolean(false)

    @Volatile
    private var activeRegistry: BinderProxyRegistry? = null

    fun markGuestApplicationReady(ready: Boolean) {
        guestAppReady.set(ready)
    }

    fun currentRegistry(): BinderProxyRegistry? = activeRegistry

    override fun installProxies(request: GuestBootstrapRequest): AppResult<BinderInstallReport> {
        registerGuestProviderAuthorities(request)
        val virtualDelegate = SandboxVirtualPackageDelegate(
            packageStore = packageStore,
            resolver = componentResolver,
            pathLayout = SandboxPathLayout(request.sandboxRoot),
            userId = request.packageRecord.userId,
            hostUid = request.hostUid,
            stealthPolicy = request.stealthPolicy,
            packageSignature = request.packageSignature,
            hiddenPackageNames = request.hiddenPackageNames,
            hostPackageName = request.hostPackageName,
            activeGuestPackageName = request.packageRecord.packageName,
        )
        val binderContext = createBinderContext(request)
        val delegates = BinderProxyDelegates(
            activityLaunchCallback = createLaunchCallback(virtualDelegate),
            sharedActivityThreadHandlerProxy = handlerHolder.current(),
            activityStartIntentDelegate = createStartActivityDelegate(request),
            activityServiceIntentDelegate = createServiceIntentDelegate(request),
            virtualPackageDelegate = virtualDelegate,
        )
        val registry = BinderProxyRegistry.createDefault(
            binderContext = binderContext,
            serviceManagerHook = serviceManagerHook,
            delegates = delegates,
        )
        registry.getTypedProxy(
            ActivityThreadHandlerProxy.SERVICE_NAME,
            ActivityThreadHandlerProxy::class.java,
        )?.let(handlerHolder::rememberIfAbsent)
        val report = registry.installAll()
        activeRegistry = registry
        installSecondaryServiceFallback(binderContext, registry)
        return evaluateInstallReport(request.packageRecord.packageName, report)
    }

    private fun installSecondaryServiceFallback(binderContext: BinderContext, registry: BinderProxyRegistry) {
        val fallback = ServiceManagerFallbackHook(
            binderContext = binderContext,
            dedicatedServices = registry.registeredServiceNames().toSet(),
            serviceManagerHook = serviceManagerHook,
        )
        val result = fallback.install()
        if (result is AppResult.Failure) {
            logger.w(
                TAG,
                "Secondary ServiceManager fallback hook unavailable; continuing with core proxies",
                mapOf("code" to result.error.code),
                result.error.cause,
            )
        }
    }

    private fun createBinderContext(request: GuestBootstrapRequest): BinderContext = BinderContext(
        hostPackageName = request.hostPackageName,
        guestPackageName = request.packageRecord.packageName,
        userId = request.packageRecord.userId,
        hostUid = request.hostUid,
        authorityMappings = intentRewriter.currentAuthorityMappings(),
        onDiagnostic = { err ->
            logger.w(
                TAG,
                "Binder proxy diagnostic",
                mapOf("service" to err.serviceName, "code" to err.code, "method" to err.methodName),
                err.cause,
            )
        },
    )

    private fun evaluateInstallReport(
        packageName: String,
        report: BinderInstallReport,
    ): AppResult<BinderInstallReport> {
        val handlerResult = report.results[ActivityThreadHandlerProxy.SERVICE_NAME]
        val activeCount = report.healthSnapshot.installedCount + report.healthSnapshot.degradedCount
        return when {
            handlerResult is BinderHookResult.Failed -> AppResult.Failure(handlerResult.error)

            activeCount == 0 -> AppResult.Failure(
                EngineError.Binder(
                    serviceName = "BinderProxyRegistry",
                    methodName = "installAll",
                    code = CODE_NO_PROXIES_INSTALLED,
                    message = "All Binder proxies failed to install for $packageName",
                ),
            )

            else -> AppResult.Success(report)
        }
    }

    private fun createLaunchCallback(virtualDelegate: SandboxVirtualPackageDelegate): ActivityLaunchCallback =
        ActivityLaunchCallback { event -> resolveLaunchEvent(event, virtualDelegate) }

    private fun resolveLaunchEvent(
        event: LaunchActivityEvent,
        virtualDelegate: SandboxVirtualPackageDelegate,
    ): LaunchActivityResolution {
        val unwrapped = event.intent
            ?.let { intentRewriter.unwrapStubIntent(it) as? AppResult.Success }
            ?.data
        return if (unwrapped == null) {
            LaunchActivityResolution.PassThrough
        } else {
            buildResolutionForUnwrapped(unwrapped, virtualDelegate)
        }
    }

    private fun buildResolutionForUnwrapped(
        unwrapped: UnwrappedStubIntent,
        virtualDelegate: SandboxVirtualPackageDelegate,
    ): LaunchActivityResolution {
        val env = unwrapped.envelope
        val pkg = packageStore.get(env.targetPackageName, env.userId)
            ?: return LaunchActivityResolution.PassThrough
        val comp = componentResolver.resolveComponent(
            packageName = env.targetPackageName,
            className = env.targetClassName,
            kind = VirtualComponentKind.ACTIVITY,
            userId = env.userId,
        )
        val activityInfo = comp?.let { virtualDelegate.toActivityInfo(it, virtualDelegate.toApplicationInfo(pkg)) }
        return if (!guestAppReady.get()) {
            LaunchActivityResolution.DeferAndRequeue(
                updatedIntent = unwrapped.targetIntent,
                updatedActivityInfo = activityInfo,
            )
        } else {
            LaunchActivityResolution.Rewrite(
                targetIntent = unwrapped.targetIntent,
                targetActivityInfo = activityInfo,
            )
        }
    }

    private fun registerGuestProviderAuthorities(request: GuestBootstrapRequest) {
        request.packageRecord.components
            .filter { it.kind == VirtualComponentKind.PROVIDER }
            .flatMap { it.authorities }
            .forEach { authority ->
                intentRewriter.registerProviderAuthority(authority, request.slotIndex)
            }
    }

    private fun createStartActivityDelegate(request: GuestBootstrapRequest): ActivityStartIntentDelegate =
        ActivityStartIntentDelegate { _, intent ->
            rewriteIfVirtualActivity(intent, request)
        }

    private fun createServiceIntentDelegate(request: GuestBootstrapRequest): ActivityServiceIntentDelegate =
        ActivityServiceIntentDelegate { methodName, intent ->
            when {
                methodName == "stopService" -> handleStopVirtualService(intent, request)
                methodName.contains("Service") -> rewriteIfVirtualService(intent, request)
                else -> null
            }
        }

    private fun rewriteIfVirtualActivity(intent: Intent, request: GuestBootstrapRequest): Intent? {
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.ACTIVITY, request) ?: return null
        val rewritten = intentRewriter.rewriteActivityIntent(
            targetIntent = intent,
            slotIndex = request.slotIndex,
            targetPackageName = resolved.packageName,
            targetClassName = resolved.className,
            userId = request.packageRecord.userId,
            isTranslucent = resolved.isTranslucent,
        )
        return (rewritten as? AppResult.Success)?.data
    }

    private fun rewriteIfVirtualService(intent: Intent, request: GuestBootstrapRequest): Intent? {
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.SERVICE, request) ?: return null
        val rewritten = intentRewriter.rewriteServiceIntent(
            targetIntent = intent,
            slotIndex = request.slotIndex,
            targetPackageName = resolved.packageName,
            targetClassName = resolved.className,
            userId = request.packageRecord.userId,
        )
        return (rewritten as? AppResult.Success)?.data
    }

    private fun handleStopVirtualService(intent: Intent, request: GuestBootstrapRequest): Intent? {
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.SERVICE, request) ?: return null
        StubRuntimeHooks.serviceDispatcher?.stopVirtualService(resolved.packageName, resolved.className)
        return null
    }

    private fun resolveVirtualTarget(
        intent: Intent,
        kind: VirtualComponentKind,
        request: GuestBootstrapRequest,
    ): ResolvedVirtualTarget? {
        val userId = request.packageRecord.userId
        val component = intent.component
        return if (component != null) {
            val guestPkg = request.packageRecord.packageName
            val resolvedPkg = when {
                packageStore.contains(component.packageName, userId) -> component.packageName

                component.packageName == request.hostPackageName &&
                    componentResolver.resolveComponent(guestPkg, component.className, kind, userId) != null -> guestPkg

                else -> null
            }
            resolvedPkg?.let { pkg ->
                val record = componentResolver.resolveComponent(pkg, component.className, kind, userId)
                ResolvedVirtualTarget(
                    packageName = pkg,
                    className = component.className,
                    isTranslucent = record?.isTranslucent == true,
                )
            }
        } else {
            resolveImplicitComponent(intent, kind, userId)?.let { matched ->
                ResolvedVirtualTarget(
                    packageName = matched.packageName,
                    className = matched.className,
                    isTranslucent = matched.isTranslucent,
                )
            }
        }
    }

    private fun resolveImplicitComponent(
        intent: Intent,
        kind: VirtualComponentKind,
        userId: Int,
    ): VirtualComponentRecord? {
        val query = VirtualIntentQuery(
            action = intent.action,
            categories = intent.categories?.toSet().orEmpty(),
            packageName = intent.`package`,
            scheme = intent.scheme,
            mimeType = intent.type,
        )
        return componentResolver.resolveByQuery(query, kind, userId).firstOrNull()
    }

    private data class ResolvedVirtualTarget(
        val packageName: String,
        val className: String,
        val isTranslucent: Boolean,
    )

    companion object {
        private const val TAG = "BinderBootstrap"
        const val CODE_NO_PROXIES_INSTALLED = "ENG_BINDER_NONE_INSTALLED"
    }
}
