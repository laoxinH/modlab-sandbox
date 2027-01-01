package com.modlab.sandbox.engine.xposed

import android.app.AppComponentFactory
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.ParcelFileDescriptor
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.VirtualApp
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterfaceWrapper
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Executable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class GuestModuleLoadRequest(
    val targetPackageName: String,
    val processName: String,
    val targetAppInfo: ApplicationInfo,
    val targetClassLoader: ClassLoader,
    val candidates: List<DiscoveredXposedModule>,
    val explicitScopes: List<ModuleScope> = emptyList(),
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val isFirstPackage: Boolean = true,
    val sandboxRoot: String = "",
    val appComponentFactory: AppComponentFactory? = null,
    val moduleAppInfoFactory: (DiscoveredXposedModule) -> ApplicationInfo = { candidate ->
        ApplicationInfo().apply {
            packageName = candidate.module.packageName
            sourceDir = candidate.module.apkPath
            publicSourceDir = candidate.module.apkPath
        }
    },
    val moduleLibrarySearchPathFactory: (DiscoveredXposedModule, ApplicationInfo) -> String? = { _, appInfo ->
        appInfo.nativeLibraryDir
    },
    val remotePrefsFactory: ((DiscoveredXposedModule, String) -> SharedPreferences)? = null,
    val remoteFilesListerFactory: ((DiscoveredXposedModule) -> (() -> Array<String>))? = null,
    val remoteFileOpenerFactory: ((DiscoveredXposedModule) -> ((String) -> ParcelFileDescriptor))? = null,
)

data class ModuleLoadReport(
    val loadedModulePackages: List<String>,
    val failures: List<EngineError.Xposed>,
    val lazySkipped: Boolean = false,
    val failedModules: Map<String, String> = failures.toFailedModulesMap(),
)

typealias XposedRuntimeReport = ModuleLoadReport

fun List<EngineError.Xposed>.toFailedModulesMap(): Map<String, String> = linkedMapOf<String, String>().apply {
    for (err in this@toFailedModulesMap) {
        putIfAbsent(err.modulePackage, "${err.code}: ${err.message}")
    }
}

/**
 * Orchestrates LSPlant initialization and libxposed API 102 module loading with per-module fault isolation.
 */
class XposedRuntimeEngine(
    private val backend: ArtHookBackend = XposedNativeBridge,
    private val faultListener: XposedFaultListener = XposedFaultListener { },
    private val logSink: XposedLogSink = NO_OP_LEGACY_LOG_SINK,
    private val classLoaderFactory: ModuleClassLoaderFactory = DefaultModuleClassLoaderFactory,
    private val moduleLoader: DualSourceModuleLoader = DualSourceModuleLoader(
        hostPackageProvider = HostPackageProvider { AppResult.Success(emptyList()) },
    ),
    moduleLogSink: ModuleAwareXposedLogSink? = null,
) {
    private val extraFaultListenerRef = AtomicReference<XposedFaultListener?>(null)
    private val delegatingFaultListener = XposedFaultListener { error ->
        faultListener.onFault(error)
        extraFaultListenerRef.get()?.onFault(error)
    }

    val dispatcher: XposedChainDispatcher = XposedChainDispatcher(backend, delegatingFaultListener)

    private val initialized = AtomicBoolean(false)
    private val loadedModules = ConcurrentHashMap<String, LoadedModuleSession>()
    private val legacyModules = ConcurrentHashMap<String, LegacyXposedModuleLoader.LegacyModuleSession>()
    private val moduleLogSinkRef = AtomicReference(moduleLogSink)
    private val delegatingLogSink = ModuleAwareXposedLogSink { modulePackage, priority, tag, message, throwable ->
        moduleLogSinkRef.get()?.log(modulePackage, priority, tag, message, throwable)
        if (logSink !== NO_OP_LEGACY_LOG_SINK) {
            logSink.log(priority, tag, message, throwable)
        }
    }
    private val legacyModuleLoader = LegacyXposedModuleLoader(
        dispatcher = dispatcher,
        logSink = delegatingLogSink,
        classLoaderFactory = classLoaderFactory,
    )

    fun setModuleLogSink(sink: ModuleAwareXposedLogSink?) {
        moduleLogSinkRef.set(sink)
    }

    fun setFaultListener(listener: XposedFaultListener?) {
        extraFaultListenerRef.set(listener)
    }

    fun isInitialized(): Boolean = initialized.get()

    /**
     * Installs a framework-owned hook (not a user module) after [initialize]. Used for generic
     * runtime plumbing such as translating guest-visible `librarySearchPath` values before
     * `DexClassLoader` creates a linker namespace.
     */
    fun installFrameworkHook(
        target: Executable,
        id: String,
        hooker: XposedInterface.Hooker,
        priority: Int = XposedInterface.PRIORITY_DEFAULT,
    ): XposedInterface.HookHandle {
        check(initialized.get()) { "XposedRuntimeEngine must be initialized before installing framework hooks" }
        val spec = HookRegistrationSpec(
            modulePackage = FRAMEWORK_HOOK_PACKAGE,
            priority = priority,
            exceptionMode = XposedInterface.ExceptionMode.DEFAULT,
            id = id,
        )
        return dispatcher.registerHook(target, spec, hooker)
    }

    /**
     * Pure-Kotlin fast-path check for whether any enabled module matches `(targetPackageName, userId)`
     * without initializing [backend] or loading `libmodlab_xposed.so`.
     */
    fun hasMatchingModules(
        candidates: List<DiscoveredXposedModule>,
        explicitScopes: List<ModuleScope>,
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Boolean = moduleLoader.filterForTargetPackage(
        modules = candidates,
        explicitScopes = explicitScopes,
        targetPackageName = targetPackageName,
        userId = userId,
    ).isNotEmpty()

    fun initialize(): AppResult<Unit> {
        if (initialized.get()) {
            return AppResult.Success(Unit)
        }
        return synchronized(this) {
            if (initialized.get()) {
                AppResult.Success(Unit)
            } else {
                when (val initResult = backend.initialize()) {
                    is AppResult.Success -> {
                        LegacyXposedRuntime.bind(dispatcher, delegatingLogSink)
                        initialized.set(true)
                        AppResult.Success(Unit)
                    }

                    is AppResult.Failure -> initResult
                }
            }
        }
    }

    fun loadModulesForTarget(
        request: GuestModuleLoadRequest,
        dispatchPackageReady: Boolean = true,
    ): AppResult<ModuleLoadReport> {
        if (!initialized.get()) {
            return AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = request.targetPackageName,
                    code = "ENG_XP_NOT_INITIALIZED",
                    message = "XposedRuntimeEngine must be initialized before loading modules",
                ),
            )
        }

        val matched = moduleLoader.filterForTargetPackage(
            modules = request.candidates,
            explicitScopes = request.explicitScopes,
            targetPackageName = request.targetPackageName,
            userId = request.userId,
        )
        val loadedPackages = mutableListOf<String>()
        val failures = mutableListOf<EngineError.Xposed>()

        for (candidate in matched) {
            when (val singleResult = loadSingleModule(candidate, request, dispatchPackageReady)) {
                is AppResult.Success -> loadedPackages.add(candidate.module.packageName)

                is AppResult.Failure -> {
                    val xposedError = asXposedError(candidate.module.packageName, singleResult.error)
                    failures.add(xposedError)
                    delegatingFaultListener.onFault(xposedError)
                }
            }
        }
        return AppResult.Success(ModuleLoadReport(loadedPackages, failures))
    }

    /**
     * Phase 2 (`libxposed API 102`) callback: dispatches `onPackageReady(PackageReadyParam)` to all
     * modules already loaded in this process once `Application` / `ActivityThread.mInitialApplication`
     * has been attached and bound.
     */
    @Suppress("TooGenericExceptionCaught")
    fun dispatchPackageReady(request: GuestModuleLoadRequest): List<EngineError.Xposed> {
        if (loadedModules.isEmpty()) return emptyList()
        val readyParam = buildPackageReadyParam(request)
        val failures = mutableListOf<EngineError.Xposed>()
        for ((modulePkg, session) in loadedModules.entries) {
            try {
                session.dispatchPackageReady(readyParam)
            } catch (t: Throwable) {
                val err = EngineError.Xposed(
                    modulePackage = modulePkg,
                    code = "ENG_XP_PACKAGE_READY_FAILED",
                    message = "onPackageReady failed for $modulePkg on ${request.targetPackageName}: ${t.message}",
                    cause = t,
                    context = mapOf("targetPackage" to request.targetPackageName),
                )
                failures.add(err)
                delegatingFaultListener.onFault(err)
            }
        }
        return failures
    }

    fun unloadModule(modulePackageName: String): AppResult<Unit> {
        loadedModules.remove(modulePackageName)?.detach()
        legacyModules.remove(modulePackageName)?.detach()
        return AppResult.Success(Unit)
    }

    fun unloadAll() {
        val keys = loadedModules.keys.toList()
        keys.forEach { key -> loadedModules.remove(key)?.detach() }
        legacyModules.keys.toList().forEach { key -> legacyModules.remove(key)?.detach() }
    }

    fun loadedModulePackages(): Set<String> = loadedModules.keys.toSet() + legacyModules.keys.toSet()

    private fun loadSingleModule(
        candidate: DiscoveredXposedModule,
        request: GuestModuleLoadRequest,
        dispatchPackageReady: Boolean,
    ): AppResult<Unit> = when {
        candidate.metadataError != null -> AppResult.Failure(candidate.metadataError)
        candidate.metadata.isLegacy -> loadLegacyModule(candidate, request)
        else -> loadModernModule(candidate, request, dispatchPackageReady)
    }

    private fun loadLegacyModule(candidate: DiscoveredXposedModule, request: GuestModuleLoadRequest): AppResult<Unit> {
        // Detach any prior session for this package BEFORE loading so its hooks/callbacks are not
        // mixed with (or wiped out after) the freshly registered session.
        legacyModules.remove(candidate.module.packageName)?.detach()
        return when (val loaded = legacyModuleLoader.load(candidate, request)) {
            is AppResult.Failure -> loaded

            is AppResult.Success -> {
                legacyModules[candidate.module.packageName] = loaded.data
                AppResult.Success(Unit)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun loadModernModule(
        candidate: DiscoveredXposedModule,
        request: GuestModuleLoadRequest,
        dispatchPackageReady: Boolean,
    ): AppResult<Unit> {
        val modulePkg = candidate.module.packageName
        if (candidate.metadata.entryClasses.isEmpty()) {
            return AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = modulePkg,
                    code = XposedModuleMetadataParser.CODE_MISSING_ENTRY_CLASS,
                    message = "No entry classes declared for module $modulePkg",
                    context = mapOf("targetPackage" to request.targetPackageName),
                ),
            )
        }
        val moduleAppInfo = request.moduleAppInfoFactory(candidate)
        val xposedInterface = buildXposedInterface(candidate, moduleAppInfo, request)
        return try {
            val parentLoader = XposedModuleInterface::class.java.classLoader ?: request.targetClassLoader
            val libSearchPath = request.moduleLibrarySearchPathFactory(candidate, moduleAppInfo)
            val moduleLoader = classLoaderFactory.create(candidate.module.apkPath, libSearchPath, parentLoader)
            val instances = instantiateEntries(candidate, moduleLoader, xposedInterface)
            dispatchInitialLifecycleCallbacks(instances, request, dispatchPackageReady)
            loadedModules.put(modulePkg, LoadedModuleSession(xposedInterface, instances))?.detach()
            AppResult.Success(Unit)
        } catch (t: Throwable) {
            xposedInterface.hookRegistry.detachAll()
            val errorCode = if (t is UnsupportedModernModuleApiException) {
                XposedModuleMetadataParser.CODE_UNSUPPORTED_API
            } else {
                "ENG_XP_MODULE_LOAD_FAILED"
            }
            AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = modulePkg,
                    code = errorCode,
                    message = "Failed to load module $modulePkg for ${request.targetPackageName}: ${t.message}",
                    cause = t,
                    context = mapOf("targetPackage" to request.targetPackageName),
                ),
            )
        }
    }

    private fun buildXposedInterface(
        candidate: DiscoveredXposedModule,
        moduleAppInfo: ApplicationInfo,
        request: GuestModuleLoadRequest,
    ): ModLabXposedInterface = ModLabXposedInterface(
        modulePackage = candidate.module.packageName,
        moduleAppInfo = moduleAppInfo,
        dispatcher = dispatcher,
        backend = backend,
        moduleLogSink = delegatingLogSink,
        remotePrefsProvider = request.remotePrefsFactory?.let { factory -> { group -> factory(candidate, group) } },
        remoteFilesLister = request.remoteFilesListerFactory?.invoke(candidate),
        remoteFileOpener = request.remoteFileOpenerFactory?.invoke(candidate),
        frameworkProperties = ModLabXposedInterface.resolveFrameworkProperties(
            advertiseSystemCapCompat = candidate.module.advertiseSystemCapCompat,
        ),
    )

    private fun instantiateEntries(
        candidate: DiscoveredXposedModule,
        moduleClassLoader: ClassLoader,
        xposedInterface: ModLabXposedInterface,
    ): List<XposedModuleInterface> = candidate.metadata.entryClasses.map { className ->
        val loadedClass = moduleClassLoader.loadClass(className)
        val ctor = resolveNoArgConstructor(loadedClass, className)
        ctor.isAccessible = true
        val instance = ctor.newInstance()
        require(instance is XposedModuleInterface) {
            "Entry class $className does not implement XposedModuleInterface"
        }
        if (instance is XposedInterfaceWrapper) {
            instance.attachFramework(xposedInterface) { xposedInterface.hookRegistry.detachAll() }
        }
        instance
    }

    private fun resolveNoArgConstructor(loadedClass: Class<*>, className: String) = try {
        loadedClass.getDeclaredConstructor()
    } catch (ex: NoSuchMethodException) {
        val hasApi100Ctor = loadedClass.declaredConstructors.any { it.parameterCount == 2 }
        val detail = if (hasApi100Ctor) {
            "Entry class $className lacks a no-arg constructor (compiled for incompatible libxposed API 100)"
        } else {
            "Entry class $className lacks a no-arg constructor required by libxposed API 101–102"
        }
        throw UnsupportedModernModuleApiException(detail, ex)
    }

    private class UnsupportedModernModuleApiException(message: String, cause: Throwable) :
        IllegalStateException(message, cause)

    private fun dispatchInitialLifecycleCallbacks(
        instances: List<XposedModuleInterface>,
        request: GuestModuleLoadRequest,
        dispatchPackageReady: Boolean,
    ) {
        val moduleLoadedParam = ModLabModuleLoadedParam(
            systemServer = false,
            processName = request.processName,
        )
        val packageLoadedParam = ModLabPackageLoadedParam(
            packageName = request.targetPackageName,
            appInfo = request.targetAppInfo,
            firstPackage = request.isFirstPackage,
            defaultClassLoader = request.targetClassLoader,
        )
        val packageReadyParam = if (dispatchPackageReady) buildPackageReadyParam(request) else null
        for (instance in instances) {
            instance.onModuleLoaded(moduleLoadedParam)
            instance.onPackageLoaded(packageLoadedParam)
            if (packageReadyParam != null) {
                instance.onPackageReady(packageReadyParam)
            }
        }
    }

    private fun buildPackageReadyParam(request: GuestModuleLoadRequest): ModLabPackageReadyParam =
        ModLabPackageReadyParam(
            packageName = request.targetPackageName,
            appInfo = request.targetAppInfo,
            firstPackage = request.isFirstPackage,
            defaultClassLoader = request.targetClassLoader,
            readyClassLoader = request.targetClassLoader,
            componentFactory = request.appComponentFactory ?: AppComponentFactory(),
        )

    private fun asXposedError(
        modulePackage: String,
        error: com.modlab.sandbox.core.error.ModLabError,
    ): EngineError.Xposed = error as? EngineError.Xposed ?: EngineError.Xposed(
        modulePackage = modulePackage,
        code = error.code,
        message = error.message,
        cause = error.cause,
        context = error.context,
    )

    private class LoadedModuleSession(
        private val xposedInterface: ModLabXposedInterface,
        private val instances: List<XposedModuleInterface>,
    ) {
        fun dispatchPackageReady(param: ModLabPackageReadyParam) {
            for (instance in instances) {
                instance.onPackageReady(param)
            }
        }

        fun detach() {
            xposedInterface.hookRegistry.detachAll()
            instances.filterIsInstance<XposedInterfaceWrapper>().forEach { wrapper ->
                runCatching { wrapper.detach() }
            }
        }
    }

    companion object {
        const val FRAMEWORK_HOOK_PACKAGE = "com.modlab.sandbox.engine.xposed.framework"
        private val NO_OP_LEGACY_LOG_SINK: XposedLogSink = XposedLogSink { _, _, _, _ -> }
    }
}
