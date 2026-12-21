package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Context
import android.content.pm.PackageManager
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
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
import com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerProxy
import com.modlab.sandbox.engine.binder.proxies.NewIntentUnwrapper
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.toDomain
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.GuestRealInstallPaths
import com.modlab.sandbox.engine.sandbox.pkg.SandboxVirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestJobInfoRewriter
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Step 3 implementation: installs all core SystemService Binder proxies via [BinderProxyRegistry],
 * attaches the [ActivityThreadHandlerProxy] callback to rewrite `LaunchActivityItem` stub intents,
 * and wires [GuestSlotProcessRouter] for cross-slot Activity/Service/ContentProvider routing.
 */
class DefaultBinderProxyBootstrapStep(
    private val packageStore: VirtualPackageStore,
    private val componentResolver: VirtualComponentResolver,
    private val intentRewriter: StubIntentRewriter,
    private val handlerHolder: SharedActivityThreadHandlerHolder = SharedActivityThreadHandlerHolder(),
    private val serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val controlChannel: GuestControlChannel? = null,
    private val apkSignatureExtractor: ((VirtualPackageRecord) -> PackageSignatureSnapshot?)? = null,
    private val guestContextProvider: () -> Context? = { null },
    private val logger: ModLabLogger = NoOpModLabLogger,
) : BinderProxyBootstrapStep {
    private val guestAppReady = AtomicBoolean(false)

    @Volatile
    private var activeRegistry: BinderProxyRegistry? = null

    @Volatile
    private var guestClassLoader: ClassLoader? = null

    fun markGuestApplicationReady(ready: Boolean) {
        guestAppReady.set(ready)
    }

    override fun onGuestClassLoaderReady(classLoader: ClassLoader) {
        guestClassLoader = classLoader
        handlerHolder.current()?.guestClassLoader = classLoader
    }

    fun currentRegistry(): BinderProxyRegistry? = activeRegistry

    override fun installProxies(request: GuestBootstrapRequest): AppResult<BinderInstallReport> {
        registerLocalProviderAuthorities(request)
        val binderContext = createBinderContext(request)
        val delegates = buildBinderDelegates(request)
        val registry = BinderProxyRegistry.createDefault(
            binderContext = binderContext,
            serviceManagerHook = serviceManagerHook,
            delegates = delegates,
        )
        registry.getTypedProxy(
            ActivityThreadHandlerProxy.SERVICE_NAME,
            ActivityThreadHandlerProxy::class.java,
        )?.let { handlerProxy ->
            handlerHolder.rememberIfAbsent(handlerProxy)
            guestClassLoader?.let { handlerProxy.guestClassLoader = it }
        }
        val loopbackMode = BinderLoopbackBootstrapper.resolveMode(request.stealthPolicy)
        val stubDexCacheDir = resolveStubDexCacheDir(request.sandboxRoot)
        val loopbackPlan = BinderLoopbackBootstrapper.prepareAndInstall(
            mode = loopbackMode,
            registry = registry,
            binderContext = binderContext,
            dexCacheDir = stubDexCacheDir,
            logger = logger,
        )
        val report = registry.installAll(loopbackHandledServices = loopbackPlan.boundServices)
        activeRegistry = registry
        if (!loopbackPlan.skipServiceManagerFallback) {
            installSecondaryServiceFallback(binderContext, registry)
        }
        return evaluateInstallReport(request.packageRecord.packageName, report)
    }

    private fun buildBinderDelegates(request: GuestBootstrapRequest): BinderProxyDelegates {
        val virtualDelegate = createVirtualPackageDelegate(request)
        val pathLayout = SandboxPathLayout(request.sandboxRoot)
        val installInterceptor = createInstallInterceptor(request, pathLayout)
        val packageInstallerDelegate = GuestPackageInstallerDelegate(
            hostPackageName = request.hostPackageName,
            guestPackageName = request.packageRecord.packageName,
            userId = request.packageRecord.userId,
            pathLayout = pathLayout,
            contextProvider = guestContextProvider,
            logger = logger,
        )
        val router = GuestSlotProcessRouter(
            request = request,
            packageStore = packageStore,
            componentResolver = componentResolver,
            intentRewriter = intentRewriter,
            controlChannel = controlChannel,
            packageInstallInterceptor = installInterceptor,
            logger = logger,
        )
        return BinderProxyDelegates(
            activityLaunchCallback = createLaunchCallback(virtualDelegate),
            newIntentUnwrapper = NewIntentUnwrapper(::unwrapNewIntentWithGuestLoader),
            sharedActivityThreadHandlerProxy = handlerHolder.current(),
            activityStartIntentDelegate = createGuardedStartActivityDelegate(router),
            activityServiceIntentDelegate = router.createServiceIntentDelegate(),
            virtualPackageDelegate = virtualDelegate,
            jobInfoDelegate = GuestJobInfoRewriter(
                hostPackageName = request.hostPackageName,
                guestPackageName = request.packageRecord.packageName,
                userId = request.packageRecord.userId,
                slotIndex = request.slotIndex,
            ),
            contentProviderResolutionDelegate = router.createContentProviderResolutionDelegate(),
            contentProviderUriTransformer = router.createContentProviderUriTransformer(),
            taskDescriptionProtector = GuestTaskDescriptionPatcher.createProtector(),
            notificationIconConverter = GuestNotificationIconConverter.create(),
            packageInstallerDelegate = packageInstallerDelegate,
        )
    }

    private fun createInstallInterceptor(
        request: GuestBootstrapRequest,
        pathLayout: SandboxPathLayout,
    ): GuestPackageInstallInterceptor = GuestPackageInstallInterceptor(
        hostPackageName = request.hostPackageName,
        guestPackageName = request.packageRecord.packageName,
        userId = request.packageRecord.userId,
        pathLayout = pathLayout,
        contextProvider = guestContextProvider,
        isInstalledGuestPackage = { pkg ->
            pkg == request.packageRecord.packageName ||
                pkg in request.sandboxPackageNames ||
                packageStore.contains(pkg, request.packageRecord.userId)
        },
        logger = logger,
    )

    private fun createVirtualPackageDelegate(request: GuestBootstrapRequest): SandboxVirtualPackageDelegate =
        SandboxVirtualPackageDelegate(
            packageStore = packageStore,
            resolver = componentResolver,
            pathLayout = SandboxPathLayout(request.sandboxRoot),
            userId = request.packageRecord.userId,
            hostUid = request.hostUid,
            stealthPolicy = request.stealthPolicy,
            packageSignature = request.packageSignature,
            hiddenPackageNames = request.hiddenPackageNames,
            activeLoadedModulePackages = request.activeModulePackages,
            siblingSandboxPackages = request.sandboxPackageNames,
            remotePackageFetcher = ::fetchAndCacheSiblingVirtualPackage,
            apkSignatureExtractor = apkSignatureExtractor ?: ::extractFallbackJarSignature,
            hostPackageName = request.hostPackageName,
            activeGuestPackageName = request.packageRecord.packageName,
            realInstallPaths = GuestRealInstallPaths(
                sourceDir = request.realInstallSourceDir,
                splitDirs = request.realInstallSplitDirs,
                nativeLibDir = request.realInstallNativeLibDir,
                nativeLibDirSafe = request.realInstallNativeLibDirSafe,
            ),
            permissionGrantedChecker = { permission ->
                runCatching {
                    guestContextProvider()?.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
            },
            logger = logger,
        )

    private fun extractFallbackJarSignature(record: VirtualPackageRecord): PackageSignatureSnapshot? {
        val apkFile = java.io.File(record.baseApkPath)
        if (!apkFile.isFile) return null
        return (
            com.modlab.sandbox.engine.stealth.signature.OriginalSignatureExtractor.extractFromApkJar(
                apkFile,
                record.packageName,
                record.versionCode,
            ) as? AppResult.Success
            )?.data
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
        guestProcessName = request.resolvedProcessName,
        userId = request.packageRecord.userId,
        hostUid = request.hostUid,
        slotIndex = request.slotIndex,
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

    private fun unwrapNewIntentWithGuestLoader(stubIntent: android.content.Intent): android.content.Intent? {
        val target = (intentRewriter.unwrapStubIntent(stubIntent) as? AppResult.Success)?.data?.targetIntent
        if (target != null) {
            guestClassLoader?.let { loader -> runCatching { target.setExtrasClassLoader(loader) } }
        }
        return target
    }

    internal fun createGuardedStartActivityDelegate(
        router: GuestSlotProcessRouter,
    ): com.modlab.sandbox.engine.binder.proxies.ActivityStartIntentDelegate {
        val inner = router.createStartActivityDelegate()
        return object : com.modlab.sandbox.engine.binder.proxies.ActivityStartIntentDelegate {
            override fun rewriteStartIntent(
                methodName: String,
                intent: android.content.Intent,
            ): android.content.Intent? = guardRewrite(methodName, inner.rewriteStartIntent(methodName, intent))

            override fun rewriteStartIntent(
                methodName: String,
                intent: android.content.Intent,
                hasResultTo: Boolean,
            ): android.content.Intent? =
                guardRewrite(methodName, inner.rewriteStartIntent(methodName, intent, hasResultTo))

            override fun rewriteStartIntent(
                methodName: String,
                intent: android.content.Intent,
                hasResultTo: Boolean,
                resolvedType: String?,
            ): android.content.Intent? =
                guardRewrite(methodName, inner.rewriteStartIntent(methodName, intent, hasResultTo, resolvedType))
        }
    }

    private fun guardRewrite(methodName: String, rewritten: android.content.Intent?): android.content.Intent? {
        if (rewritten != null && handlerHolder.current()?.ensureFrontmostCallback() == true) {
            logger.i(TAG, "Re-seated displaced ActivityThread.mH.mCallback before $methodName")
        }
        return rewritten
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
        guestClassLoader?.let { loader -> runCatching { unwrapped.targetIntent.setExtrasClassLoader(loader) } }
        GuestContextIdentityPatcher.recordActiveGuestActivity(env.targetPackageName, env.targetClassName)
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

    private fun fetchAndCacheSiblingVirtualPackage(packageName: String, userId: Int): VirtualPackageRecord? {
        val channel = controlChannel ?: return null
        val fetched = (channel.fetchVirtualPackage(packageName, userId) as? AppResult.Success)?.data ?: return null
        val domain = fetched.toDomain()
        runBlocking { packageStore.put(domain) }
        return domain
    }

    private fun registerLocalProviderAuthorities(request: GuestBootstrapRequest) {
        val pkgName = request.packageRecord.packageName
        val currentProcess = request.resolvedProcessName
        request.packageRecord.components
            .filter { comp ->
                comp.kind == VirtualComponentKind.PROVIDER &&
                    ProcessSlotPool.normalizeProcessName(pkgName, comp.processName) == currentProcess
            }
            .flatMap { it.authorities }
            .forEach { authority ->
                intentRewriter.registerProviderAuthority(authority, request.slotIndex)
            }
    }

    private fun resolveStubDexCacheDir(sandboxRoot: String): java.io.File? {
        val root = java.io.File(sandboxRoot)
        val appDataRoot = root.parentFile?.takeIf { it.name == "files" }?.parentFile
        return java.io.File(appDataRoot ?: root, "code_cache")
    }

    companion object {
        private const val TAG = "BinderBootstrap"
        const val CODE_NO_PROXIES_INSTALLED = "ENG_BINDER_NONE_INSTALLED"
    }
}
