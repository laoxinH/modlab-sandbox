package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.xposed.GuestModuleLoadRequest
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import com.modlab.sandbox.engine.xposed.XposedRuntimeEngine

/**
 * Step 5 implementation: initializes LSPlant and loads scoped `libxposed API 102` modules.
 */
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
            return AppResult.Success(
                ModuleLoadReport(
                    loadedModulePackages = emptyList(),
                    failures = emptyList(),
                    lazySkipped = true,
                ),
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
        sandboxRoot = request.sandboxRoot,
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
