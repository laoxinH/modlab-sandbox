package com.modlab.sandbox.engine.xposed

import android.content.res.XResources
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import de.robv.android.xposed.IXposedHookInitPackageResources
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_InitPackageResources
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.libxposed.api.XposedModuleInterface
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Isolated loader for legacy Xposed API 82–93 modules (`assets/xposed_init`).
 *
 * Keeps legacy lifecycle orchestration decoupled from [XposedRuntimeEngine] and guarantees:
 * 1. Pure [IXposedHookZygoteInit] modules registering callbacks via [XposedBridge.hookLoadPackage]
 *    have their callbacks dispatched once.
 * 2. Multiple legacy modules loaded into the same guest never trigger duplicate global callback
 *    dispatches for previously loaded modules.
 * 3. Failures and unloads cleanly detach all hook handles and per-module callbacks.
 */
internal class LegacyXposedModuleLoader(
    private val dispatcher: XposedChainDispatcher,
    private val logSink: ModuleAwareXposedLogSink,
    private val classLoaderFactory: ModuleClassLoaderFactory,
) {
    internal class LegacyModuleSession(private val modulePackage: String) {
        fun detach() {
            LegacyXposedRuntime.detachModule(modulePackage)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun load(candidate: DiscoveredXposedModule, request: GuestModuleLoadRequest): AppResult<LegacyModuleSession> {
        val modulePkg = candidate.module.packageName
        if (candidate.metadata.entryClasses.isEmpty()) {
            return AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = modulePkg,
                    code = XposedModuleMetadataParser.CODE_MISSING_ENTRY_CLASS,
                    message = "No entry classes declared in assets/xposed_init for module $modulePkg",
                    context = mapOf("targetPackage" to request.targetPackageName),
                ),
            )
        }
        LegacyXposedRuntime.bind(
            dispatcher = dispatcher,
            logSink = logSink,
            sandboxRoot = request.sandboxRoot,
            userId = request.userId,
        )
        return try {
            val entries = instantiateEntries(candidate, request)
            dispatchModuleLifecycle(modulePkg, candidate, request, entries)
            AppResult.Success(LegacyModuleSession(modulePkg))
        } catch (t: Throwable) {
            LegacyXposedRuntime.detachModule(modulePkg)
            AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = modulePkg,
                    code = CODE_LEGACY_LOAD_FAILED,
                    message = "Failed to load legacy Xposed module $modulePkg: ${t.message}",
                    cause = t,
                    context = mapOf("targetPackage" to request.targetPackageName),
                ),
            )
        }
    }

    private fun instantiateEntries(candidate: DiscoveredXposedModule, request: GuestModuleLoadRequest): List<Any> {
        val moduleAppInfo = request.moduleAppInfoFactory(candidate)
        val parentLoader = XposedModuleInterface::class.java.classLoader ?: request.targetClassLoader
        val libSearchPath = request.moduleLibrarySearchPathFactory(candidate, moduleAppInfo)
        val legacyLoader = classLoaderFactory.create(candidate.module.apkPath, libSearchPath, parentLoader)
        val instances = candidate.metadata.entryClasses.map { className ->
            val loadedClass = legacyLoader.loadClass(className)
            val ctor = loadedClass.getDeclaredConstructor()
            ctor.isAccessible = true
            ctor.newInstance()
        }
        val hasHookInterface = instances.any { instance ->
            instance is IXposedHookZygoteInit ||
                instance is IXposedHookLoadPackage ||
                instance is IXposedHookInitPackageResources
        }
        require(hasHookInterface) {
            "Legacy entry classes do not implement any Xposed hook interface"
        }
        return instances
    }

    private fun dispatchModuleLifecycle(
        modulePkg: String,
        candidate: DiscoveredXposedModule,
        request: GuestModuleLoadRequest,
        instances: List<Any>,
    ) {
        LegacyXposedRuntime.runInModuleContext(modulePkg) {
            val hookZygote = instances.filterIsInstance<IXposedHookZygoteInit>()
            val hookLoadPackage = instances.filterIsInstance<IXposedHookLoadPackage>()
            val hookResources = instances.filterIsInstance<IXposedHookInitPackageResources>()

            if (hookZygote.isNotEmpty()) {
                val startupParam = IXposedHookZygoteInit.StartupParam().apply {
                    modulePath = candidate.module.apkPath
                    startsSystemServer = false
                }
                hookZygote.forEach { it.initZygote(startupParam) }
            }

            dispatchLoadPackageForModule(modulePkg, hookLoadPackage, request)
            dispatchInitResourcesForModule(modulePkg, hookResources, request)
        }
    }

    private fun dispatchLoadPackageForModule(
        modulePkg: String,
        entryHooks: List<IXposedHookLoadPackage>,
        request: GuestModuleLoadRequest,
    ) {
        val param = buildLoadPackageParam(request)
        entryHooks.forEach { it.handleLoadPackage(param) }

        // Dispatch callbacks registered by this module (e.g. from initZygote or handleLoadPackage)
        // exactly once, without re-triggering callbacks owned by other loaded modules.
        val dispatched = Collections.newSetFromMap(IdentityHashMap<XC_LoadPackage, Boolean>())
        val moduleCallbacks = LegacyXposedRuntime.callbackRegistry.loadPackageCallbacksFor(modulePkg)
        for (callback in moduleCallbacks) {
            if (dispatched.add(callback)) {
                runCatching { callback.handleLoadPackage(param) }
                    .onFailure { LegacyXposedRuntime.logThrowable(it) }
            }
        }
    }

    private fun dispatchInitResourcesForModule(
        modulePkg: String,
        entryHooks: List<IXposedHookInitPackageResources>,
        request: GuestModuleLoadRequest,
    ) {
        val moduleCallbacks = LegacyXposedRuntime.callbackRegistry.resourceCallbacksFor(modulePkg)
        if (entryHooks.isEmpty() && moduleCallbacks.isEmpty()) return
        val param = XC_InitPackageResources.InitPackageResourcesParam(
            XposedBridge.CopyOnWriteSortedSet(),
        ).apply {
            packageName = request.targetPackageName
            res = XResources(request.targetPackageName)
        }
        entryHooks.forEach { hook ->
            runCatching { hook.handleInitPackageResources(param) }
                .onFailure { LegacyXposedRuntime.logThrowable(it) }
        }
        moduleCallbacks.forEach { callback ->
            runCatching { callback.handleInitPackageResources(param) }
                .onFailure { LegacyXposedRuntime.logThrowable(it) }
        }
    }

    private fun buildLoadPackageParam(request: GuestModuleLoadRequest): XC_LoadPackage.LoadPackageParam =
        XC_LoadPackage.LoadPackageParam(XposedBridge.CopyOnWriteSortedSet()).apply {
            packageName = request.targetPackageName
            processName = request.processName
            classLoader = request.targetClassLoader
            appInfo = request.targetAppInfo
            isFirstApplication = request.isFirstPackage
        }

    companion object {
        const val CODE_LEGACY_LOAD_FAILED = "ENG_XP_LEGACY_LOAD_FAILED"
    }
}
