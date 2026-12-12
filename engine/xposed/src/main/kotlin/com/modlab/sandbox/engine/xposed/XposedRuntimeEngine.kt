package com.modlab.sandbox.engine.xposed

import android.app.AppComponentFactory
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.VirtualApp
import dalvik.system.PathClassLoader
import io.github.libxposed.api.XposedInterfaceWrapper
import io.github.libxposed.api.XposedModuleInterface
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

fun interface ModuleClassLoaderFactory {
    fun create(apkPath: String, parent: ClassLoader): ClassLoader
}

object DefaultModuleClassLoaderFactory : ModuleClassLoaderFactory {
    override fun create(apkPath: String, parent: ClassLoader): ClassLoader {
        File(apkPath).takeIf(File::isFile)?.setReadOnly()
        return PathClassLoader(apkPath, parent)
    }
}

data class GuestModuleLoadRequest(
    val targetPackageName: String,
    val processName: String,
    val targetAppInfo: ApplicationInfo,
    val targetClassLoader: ClassLoader,
    val candidates: List<DiscoveredXposedModule>,
    val explicitScopes: List<ModuleScope> = emptyList(),
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val isFirstPackage: Boolean = true,
    val appComponentFactory: AppComponentFactory? = null,
    val moduleAppInfoFactory: (DiscoveredXposedModule) -> ApplicationInfo = { candidate ->
        ApplicationInfo().apply {
            packageName = candidate.module.packageName
            sourceDir = candidate.module.apkPath
            publicSourceDir = candidate.module.apkPath
        }
    },
)

data class ModuleLoadReport(
    val loadedModulePackages: List<String>,
    val failures: List<EngineError.Xposed>,
    val lazySkipped: Boolean = false,
)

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
    private val moduleLogSinkRef = AtomicReference(moduleLogSink)
    private val delegatingLogSink = ModuleAwareXposedLogSink { modulePackage, priority, tag, message, throwable ->
        moduleLogSinkRef.get()?.log(modulePackage, priority, tag, message, throwable)
        if (logSink !== NO_OP_LEGACY_LOG_SINK) {
            logSink.log(priority, tag, message, throwable)
        }
    }

    fun setModuleLogSink(sink: ModuleAwareXposedLogSink?) {
        moduleLogSinkRef.set(sink)
    }

    fun setFaultListener(listener: XposedFaultListener?) {
        extraFaultListenerRef.set(listener)
    }

    fun isInitialized(): Boolean = initialized.get()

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
                        initialized.set(true)
                        AppResult.Success(Unit)
                    }

                    is AppResult.Failure -> initResult
                }
            }
        }
    }

    fun loadModulesForTarget(request: GuestModuleLoadRequest): AppResult<ModuleLoadReport> {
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
            when (val singleResult = loadSingleModule(candidate, request)) {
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

    fun unloadModule(modulePackageName: String): AppResult<Unit> {
        val session = loadedModules.remove(modulePackageName)
            ?: return AppResult.Success(Unit)
        session.detach()
        return AppResult.Success(Unit)
    }

    fun unloadAll() {
        val keys = loadedModules.keys.toList()
        keys.forEach { key -> loadedModules.remove(key)?.detach() }
    }

    fun loadedModulePackages(): Set<String> = loadedModules.keys.toSet()

    @Suppress("TooGenericExceptionCaught")
    private fun loadSingleModule(candidate: DiscoveredXposedModule, request: GuestModuleLoadRequest): AppResult<Unit> {
        val modulePkg = candidate.module.packageName
        val xposedInterface = ModLabXposedInterface(
            modulePackage = modulePkg,
            moduleAppInfo = request.moduleAppInfoFactory(candidate),
            dispatcher = dispatcher,
            backend = backend,
            moduleLogSink = delegatingLogSink,
        )
        return try {
            val parentLoader = XposedModuleInterface::class.java.classLoader ?: request.targetClassLoader
            val moduleLoader = classLoaderFactory.create(candidate.module.apkPath, parentLoader)
            val instances = instantiateEntries(candidate, moduleLoader, xposedInterface)
            dispatchLifecycleCallbacks(instances, request)
            loadedModules.put(modulePkg, LoadedModuleSession(xposedInterface, instances))?.detach()
            AppResult.Success(Unit)
        } catch (t: Throwable) {
            xposedInterface.hookRegistry.detachAll()
            AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = modulePkg,
                    code = "ENG_XP_MODULE_LOAD_FAILED",
                    message = "Failed to load module $modulePkg for ${request.targetPackageName}: ${t.message}",
                    cause = t,
                    context = mapOf("targetPackage" to request.targetPackageName),
                ),
            )
        }
    }

    private fun instantiateEntries(
        candidate: DiscoveredXposedModule,
        moduleClassLoader: ClassLoader,
        xposedInterface: ModLabXposedInterface,
    ): List<XposedModuleInterface> = candidate.metadata.entryClasses.map { className ->
        val loadedClass = moduleClassLoader.loadClass(className)
        val ctor = loadedClass.getDeclaredConstructor()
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

    private fun dispatchLifecycleCallbacks(instances: List<XposedModuleInterface>, request: GuestModuleLoadRequest) {
        val moduleLoadedParam = ModLabModuleLoadedParam(
            systemServer = false,
            processName = request.processName,
        )
        val packageReadyParam = ModLabPackageReadyParam(
            packageName = request.targetPackageName,
            appInfo = request.targetAppInfo,
            firstPackage = request.isFirstPackage,
            defaultClassLoader = request.targetClassLoader,
            readyClassLoader = request.targetClassLoader,
            componentFactory = request.appComponentFactory ?: AppComponentFactory(),
        )
        for (instance in instances) {
            instance.onModuleLoaded(moduleLoadedParam)
            instance.onPackageLoaded(packageReadyParam)
            instance.onPackageReady(packageReadyParam)
        }
    }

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
        fun detach() {
            xposedInterface.hookRegistry.detachAll()
            instances.filterIsInstance<XposedInterfaceWrapper>().forEach { wrapper ->
                runCatching { wrapper.detach() }
            }
        }
    }

    companion object {
        private val NO_OP_LEGACY_LOG_SINK: XposedLogSink = XposedLogSink { _, _, _, _ -> }
    }
}
