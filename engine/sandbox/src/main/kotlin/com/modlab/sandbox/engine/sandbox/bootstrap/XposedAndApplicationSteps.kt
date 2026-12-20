package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.Context
import android.content.pm.ProviderInfo
import android.os.Bundle
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualMetaEntry
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import com.modlab.sandbox.engine.xposed.GuestModuleLoadRequest
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import com.modlab.sandbox.engine.xposed.XposedRuntimeEngine

/**
 * Step 5 implementation: initializes LSPlant and loads scoped `libxposed API 102` modules.
 */
private const val TAG_XPOSED_BOOTSTRAP = "XposedBootstrap"

class DefaultXposedBootstrapStep(
    private val xposedRuntimeEngine: XposedRuntimeEngine,
    private val assetPreparer: ModuleRuntimeAssetPreparer = ModuleRuntimeAssetPreparer(),
    private val onAfterModuleLoad: () -> Unit = {},
    private val logger: ModLabLogger = NoOpModLabLogger,
) : XposedBootstrapStep {
    override fun initializeAndLoadModules(
        request: GuestBootstrapRequest,
        environment: GuestEnvironment,
    ): AppResult<ModuleLoadReport> {
        val hasMatchingModules = xposedRuntimeEngine.hasMatchingModules(
            candidates = request.moduleCandidates,
            explicitScopes = request.explicitScopes,
            targetPackageName = request.packageRecord.packageName,
            userId = request.packageRecord.userId,
        )
        if (request.stealthPolicy.isLazyXposedActive && !hasMatchingModules) {
            val needsLinkerPathHook = GuestDexClassLoaderPathHook.hasExternalLibraries(
                sandboxRoot = request.sandboxRoot,
                packageName = request.packageRecord.packageName,
                userId = request.packageRecord.userId,
            )
            if (!needsLinkerPathHook) {
                return AppResult.Success(
                    ModuleLoadReport(
                        loadedModulePackages = emptyList(),
                        failures = emptyList(),
                        lazySkipped = true,
                    ),
                )
            }
            logger.i(
                TAG_XPOSED_BOOTSTRAP,
                "Lazy Xposed overridden for linker path hook",
                mapOf("packageName" to request.packageRecord.packageName),
            )
        }
        return when (val initResult = xposedRuntimeEngine.initialize()) {
            is AppResult.Failure -> initResult

            is AppResult.Success -> {
                GuestDexClassLoaderPathHook.install(
                    engine = xposedRuntimeEngine,
                    sandboxRoot = request.sandboxRoot,
                    packageName = request.packageRecord.packageName,
                    userId = request.packageRecord.userId,
                    logger = logger,
                )
                // libxposed API 102 dispatches onPackageReady once the ready ClassLoader is built
                // and BEFORE Application.attach / onCreate so modules hooking attachBaseContext work.
                val loadResult = xposedRuntimeEngine.loadModulesForTarget(
                    request = buildModuleLoadRequest(request, environment),
                    dispatchPackageReady = true,
                )
                runCatching { onAfterModuleLoad() }
                loadResult
            }
        }
    }

    /**
     * Phase 2 (`libxposed API 102`) dispatch invoked from Step 6 after guest [Application] is
     * attached and bound to `ActivityThread.mInitialApplication`, right before `Application.onCreate()`.
     */
    fun dispatchPackageReady(request: GuestBootstrapRequest, environment: GuestEnvironment) {
        if (!xposedRuntimeEngine.isInitialized()) return
        xposedRuntimeEngine.dispatchPackageReady(buildModuleLoadRequest(request, environment))
        runCatching { onAfterModuleLoad() }
    }

    private fun buildModuleLoadRequest(
        request: GuestBootstrapRequest,
        environment: GuestEnvironment,
    ): GuestModuleLoadRequest = GuestModuleLoadRequest(
        targetPackageName = request.packageRecord.packageName,
        processName = request.resolvedProcessName,
        targetAppInfo = environment.applicationInfo,
        targetClassLoader = environment.classLoader,
        candidates = request.moduleCandidates,
        explicitScopes = request.explicitScopes,
        userId = request.packageRecord.userId,
        isFirstPackage = true,
        appComponentFactory = environment.appComponentFactory,
        moduleAppInfoFactory = { candidate -> assetPreparer.resolveApplicationInfo(candidate, request.sandboxRoot) },
        moduleLibrarySearchPathFactory = { candidate, appInfo ->
            assetPreparer.buildLibrarySearchPath(candidate, appInfo)
        },
        remotePrefsFactory = { candidate, group ->
            assetPreparer.remoteStorageFor(request.sandboxRoot, candidate.module.packageName).getPreferences(group)
        },
        remoteFilesListerFactory = { candidate ->
            val storage = assetPreparer.remoteStorageFor(request.sandboxRoot, candidate.module.packageName)
            storage::listFiles
        },
        remoteFileOpenerFactory = { candidate ->
            val storage = assetPreparer.remoteStorageFor(request.sandboxRoot, candidate.module.packageName)
            storage::openFile
        },
    )
}

/**
 * Step 6 implementation: instantiates guest [Application], attaches isolated [Context],
 * installs guest `ContentProvider`s, and invokes `Application.onCreate()`.
 */
class DefaultGuestApplicationLauncher(
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
    private val stateBinder: ActivityThreadStateBinder = ActivityThreadStateBinder(),
    private val xposedServiceHandshakeInjector: XposedServiceHandshakeInjector? = null,
    private val onBeforeApplicationCreate: (GuestBootstrapRequest, GuestEnvironment) -> Unit = { _, _ -> },
    private val onApplicationReady: () -> Unit = {},
    private val webViewSuffixSetter: (String) -> Unit = { suffix ->
        runCatching { android.webkit.WebView.setDataDirectorySuffix(suffix) }
    },
    private val logger: ModLabLogger = NoOpModLabLogger,
) : GuestApplicationLauncher {
    override fun launchApplication(
        request: GuestBootstrapRequest,
        environment: GuestEnvironment,
    ): AppResult<GuestApplicationSession> = runCatchingResult(
        errorMapper = { cause ->
            val pkg = request.packageRecord.packageName
            EngineError.Process(
                slotIndex = request.slotIndex,
                packageName = pkg,
                code = CODE_APP_LAUNCH_FAILED,
                message = "Failed to start guest Application for $pkg: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        executeApplicationStartup(request, environment)
    }

    private fun executeApplicationStartup(
        request: GuestBootstrapRequest,
        environment: GuestEnvironment,
    ): GuestApplicationSession {
        val guestProviders = buildProviderInfos(environment, request.resolvedProcessName)
        // Follow exact AOSP LoadedApk.makeApplicationInner / handleBindApplication order:
        // 1) Sync mBoundApplication.providers & clear host mInitialApplication before instantiateApplication;
        // 2) Instantiate guest Application via AppComponentFactory & run Application.attach(guestContext);
        // 3) Bind LoadedApk.mApplication & ActivityThread.mInitialApplication (preserving swaps);
        // 4) Install remaining mBoundApplication.providers and dispatch callApplicationOnCreate.
        stateBinder.updateBoundApplicationProviders(guestProviders)
        stateBinder.clearHostApplicationState()
        val instrumentation = resolveInstrumentation()
        val (application, alreadyAttached) = instantiateGuestApplication(environment, instrumentation)
        if (!alreadyAttached) {
            attachBaseContext(application, environment.guestContext)
        }
        val remainingProviders = stateBinder.readBoundApplicationProviders()
        val wrapperDeferredProviders = isDeferredByWrapper(guestProviders, remainingProviders)
        val postAttachApp = resolvePostAttachApplication(
            loadedApk = environment.loadedApk,
            createdApplication = application,
            wrapperDeferredProviders = wrapperDeferredProviders,
        )
        val bindResult = stateBinder.bindApplicationState(
            loadedApk = environment.loadedApk,
            application = postAttachApp,
            guestContext = environment.guestContext,
        )
        if (bindResult is AppResult.Failure) {
            throw IllegalStateException(bindResult.error.message, bindResult.error.cause)
        }
        isolateSubprocessWebViewDirectory(request)
        installLifecyclePatchers(postAttachApp, request)
        val providerCount = installResolvedProviders(postAttachApp, remainingProviders ?: guestProviders)
        val activeApplication = resolveActiveApplication(
            loadedApk = environment.loadedApk,
            fallback = postAttachApp,
            preserveWrapper = wrapperDeferredProviders,
        )
        if (activeApplication !== postAttachApp) {
            installLifecyclePatchers(activeApplication, request)
        }
        StaticReceiverRegistrar.registerStaticReceivers(activeApplication, environment, request.resolvedProcessName)
        xposedServiceHandshakeInjector?.injectIfDeclared(request, environment)
        onBeforeApplicationCreate(request, environment)
        callApplicationOnCreate(activeApplication)
        val postCreateInitial = stateBinder.currentInitialApplication()
        onApplicationReady()
        return GuestApplicationSession(
            application = postCreateInitial ?: activeApplication,
            installedProviderCount = providerCount,
        )
    }

    private fun isDeferredByWrapper(
        guestProviders: List<ProviderInfo>,
        remainingProviders: List<ProviderInfo>?,
    ): Boolean = guestProviders.isNotEmpty() && remainingProviders != null && remainingProviders.isEmpty()

    private fun resolvePostAttachApplication(
        loadedApk: Any?,
        createdApplication: Application,
        wrapperDeferredProviders: Boolean,
    ): Application = if (wrapperDeferredProviders) {
        createdApplication
    } else {
        stateBinder.currentLoadedApkApplication(loadedApk)
            ?: stateBinder.currentInitialApplication()
            ?: createdApplication
    }

    private fun resolveActiveApplication(
        loadedApk: Any?,
        fallback: Application,
        preserveWrapper: Boolean,
    ): Application {
        if (preserveWrapper) return fallback
        val loadedAfterProviders = stateBinder.currentLoadedApkApplication(loadedApk)
        val initialAfterProviders = stateBinder.currentInitialApplication()
        return when {
            loadedAfterProviders != null && loadedAfterProviders !== fallback -> loadedAfterProviders
            initialAfterProviders != null && initialAfterProviders !== fallback -> initialAfterProviders
            else -> loadedAfterProviders ?: initialAfterProviders ?: fallback
        }
    }

    internal fun isolateSubprocessWebViewDirectory(request: GuestBootstrapRequest) {
        val suffix = computeSubprocessWebViewSuffix(
            packageName = request.packageRecord.packageName,
            resolvedProcessName = request.resolvedProcessName,
        ) ?: return
        webViewSuffixSetter(suffix)
    }

    private fun resolveInstrumentation(): android.app.Instrumentation? {
        val atClass = (reflector.findClass(ACTIVITY_THREAD_CLASS) as? AppResult.Success)?.data
        val currentMethod = atClass?.let {
            (reflector.findMethod(it, "currentActivityThread") as? AppResult.Success)?.data
        }
        val activityThread = currentMethod?.let {
            (reflector.invokeMethod(it, null) as? AppResult.Success)?.data
        }
        val instrField = atClass?.let {
            (reflector.findField(it, "mInstrumentation") as? AppResult.Success)?.data
        }
        return if (activityThread != null && instrField != null) {
            (reflector.getFieldValue(instrField, activityThread) as? AppResult.Success)?.data
                as? android.app.Instrumentation
        } else {
            null
        }
    }

    private fun callApplicationOnCreate(application: Application) {
        val instrumentation = resolveInstrumentation()
        if (instrumentation != null) {
            instrumentation.callApplicationOnCreate(application)
        } else {
            application.onCreate()
        }
    }

    private fun installLifecyclePatchers(application: Application, request: GuestBootstrapRequest) {
        GuestContextIdentityPatcher.installActivityContextPatcher(
            application = application,
            hostPackageName = request.hostPackageName,
            hostUid = request.hostUid,
            reflector = reflector,
        )
        GuestActivityResourcesPatcher.installActivityResourcesPatcher(
            application = application,
            logger = logger,
            reflector = reflector,
        )
        GuestActivityOrientationPatcher.installOrientationSync(
            application = application,
            packageRecord = request.packageRecord,
            reflector = reflector,
        )
        GuestTaskDescriptionPatcher.installTaskDescriptionPatcher(
            application = application,
            label = GuestTaskDescriptionPatcher.formatTaskLabel(
                appLabel = request.appLabel.ifBlank { request.packageRecord.label },
                displayAlias = request.displayAlias,
                userId = request.packageRecord.userId,
                fallbackPackage = request.packageRecord.packageName,
            ),
            iconPath = request.iconPath,
            badgePolicy = request.resolvedIconBadgePolicy(),
            onLastActivityFinished = {
                StubRuntimeHooks.lifecycleHook?.onStubActivityFinished(request.slotIndex)
            },
            onFirstFrameRendered = {
                StubRuntimeHooks.lifecycleHook?.onGuestFirstFrameRendered(
                    request.slotIndex,
                    request.packageRecord.packageName,
                    request.packageRecord.userId,
                )
            },
        )
    }

    private fun instantiateGuestApplication(
        environment: GuestEnvironment,
        instrumentation: android.app.Instrumentation?,
    ): Pair<Application, Boolean> {
        val className = environment.packageRecord.applicationClassName?.takeIf { it.isNotBlank() }
        if (instrumentation != null && (className != null || environment.appComponentFactory != null)) {
            val resolvedName = className ?: Application::class.java.name
            val created = instrumentation.newApplication(
                environment.classLoader,
                resolvedName,
                environment.guestContext,
            )
            return created to true
        }
        return createGuestApplication(environment) to false
    }

    private fun createGuestApplication(environment: GuestEnvironment): Application {
        val className = environment.packageRecord.applicationClassName?.takeIf { it.isNotBlank() }
        if (className == null) {
            return Application()
        }
        val factory = environment.appComponentFactory
        if (factory != null) {
            return factory.instantiateApplication(environment.classLoader, className)
        }
        val appClass = environment.classLoader.loadClass(className)
        val ctor = appClass.getDeclaredConstructor()
        ctor.isAccessible = true
        return ctor.newInstance() as Application
    }

    private fun attachBaseContext(application: Application, guestContext: Context) {
        val attachMethodResult = reflector.findMethod(Application::class.java, "attach", Context::class.java)
        if (attachMethodResult is AppResult.Success) {
            val invokeResult = reflector.invokeMethod(attachMethodResult.data, application, guestContext)
            if (invokeResult is AppResult.Success) return
        }
        val attachBaseResult = reflector.findMethod(
            android.content.ContextWrapper::class.java,
            "attachBaseContext",
            Context::class.java,
        )
        if (attachBaseResult is AppResult.Success) {
            reflector.invokeMethod(attachBaseResult.data, application, guestContext)
        }
    }

    private fun installResolvedProviders(application: Application, providers: List<ProviderInfo>): Int =
        if (providers.isEmpty()) 0 else invokeInstallContentProviders(application, providers)

    internal fun buildProviderInfos(
        environment: GuestEnvironment,
        targetProcessName: String = environment.packageRecord.packageName,
    ): List<ProviderInfo> {
        val pkgName = environment.packageRecord.packageName
        val expectedProcess = com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool.normalizeProcessName(
            pkgName,
            targetProcessName,
        )
        return environment.packageRecord.components
            .filter { component ->
                component.kind == VirtualComponentKind.PROVIDER &&
                    component.enabled &&
                    com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool.normalizeProcessName(
                        pkgName,
                        component.processName,
                    ) == expectedProcess
            }
            .sortedByDescending { it.initOrder }
            .map { component ->
                ProviderInfo().apply {
                    packageName = component.packageName
                    name = component.className
                    processName = com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool.normalizeProcessName(
                        pkgName,
                        component.processName,
                    )
                    exported = component.exported
                    authority = component.authorities.joinToString(separator = ";")
                    flags = component.flags
                    icon = component.icon
                    labelRes = component.labelRes
                    grantUriPermissions = component.grantUriPermissions
                    initOrder = component.initOrder
                    multiprocess = component.multiprocess
                    metaData = component.metaData.toProviderMetaBundle()
                    applicationInfo = environment.applicationInfo
                    enabled = true
                }
            }
    }

    private fun List<VirtualMetaEntry>.toProviderMetaBundle(): Bundle? {
        if (isEmpty()) return null
        val bundle = Bundle()
        for (entry in this) {
            when (entry.type) {
                VirtualMetaEntry.TYPE_STRING -> bundle.putString(entry.key, entry.value)
                VirtualMetaEntry.TYPE_INT -> entry.value.toIntOrNull()?.let { bundle.putInt(entry.key, it) }
                VirtualMetaEntry.TYPE_BOOLEAN -> bundle.putBoolean(entry.key, entry.value.toBoolean())
                VirtualMetaEntry.TYPE_FLOAT -> entry.value.toFloatOrNull()?.let { bundle.putFloat(entry.key, it) }
                VirtualMetaEntry.TYPE_LONG -> entry.value.toLongOrNull()?.let { bundle.putLong(entry.key, it) }
            }
        }
        return bundle
    }

    private fun invokeInstallContentProviders(application: Application, providers: List<ProviderInfo>): Int {
        val atClass = (reflector.findClass(ACTIVITY_THREAD_CLASS) as? AppResult.Success)?.data
        val currentMethod = atClass?.let {
            (reflector.findMethod(it, "currentActivityThread") as? AppResult.Success)?.data
        }
        val activityThread = currentMethod?.let {
            (reflector.invokeMethod(it, null) as? AppResult.Success)?.data
        }
        val installMethod = atClass?.let {
            val result = reflector.findMethod(
                it,
                "installContentProviders",
                Context::class.java,
                List::class.java,
            )
            (result as? AppResult.Success)?.data
        }
        val installed = activityThread != null &&
            installMethod != null &&
            reflector.invokeMethod(installMethod, activityThread, application, providers) is AppResult.Success
        return if (installed) providers.size else 0
    }

    companion object {
        const val CODE_APP_LAUNCH_FAILED = "ENG_PROC_APP_START"
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"

        /**
         * Derives a path-safe WebView data directory suffix for non-main guest sub-processes so
         * secondary slots (`:download`, `:web`, etc.) never collide on the main process's lock.
         */
        internal fun computeSubprocessWebViewSuffix(packageName: String, resolvedProcessName: String): String? {
            if (resolvedProcessName.isBlank() || resolvedProcessName == packageName) return null
            val rawSuffix = resolvedProcessName.substringAfter(':', missingDelimiterValue = resolvedProcessName)
            val sanitized = rawSuffix.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_')
            return sanitized.ifBlank { "subprocess" }
        }
    }
}
