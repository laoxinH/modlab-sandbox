package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.AppComponentFactory
import android.content.Context
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.SandboxVirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import java.io.File

/**
 * Abstraction for creating the guest [ClassLoader], `LoadedApk`, and isolated `ContextImpl` on Android 15+.
 */
interface GuestFrameworkBridge {
    fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader

    fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?>

    fun createRawLoadedApk(applicationInfo: ApplicationInfo): AppResult<Any?> = AppResult.Success(null)

    fun resolveLoadedApkClassLoader(loadedApk: Any, nativeLibDir: String): AppResult<ClassLoader?> =
        AppResult.Success(null)

    fun readLoadedApkAppComponentFactory(loadedApk: Any): AppComponentFactory? = null

    fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context>
}

/**
 * Step 4 implementation: builds guest `LoadedApk`, AOSP `ClassLoader` (via `LoadedApk.getClassLoader()`
 * with fallback to `PathClassLoader`), and isolated `ContextImpl`.
 */
class DefaultGuestEnvironmentBuilder(
    private val hostContext: Context,
    private val packageStore: VirtualPackageStore,
    private val componentResolver: VirtualComponentResolver,
    private val frameworkBridge: GuestFrameworkBridge = AndroidGuestFrameworkBridge(),
    private val stateBinder: ActivityThreadStateBinder = ActivityThreadStateBinder(),
    private val sharedLibraryJarProvider: () -> List<String> = ::defaultFrameworkSharedLibraryJars,
    private val logger: ModLabLogger = NoOpModLabLogger,
) : GuestEnvironmentBuilder {
    override fun buildEnvironment(request: GuestBootstrapRequest): AppResult<GuestEnvironment> {
        val record = request.packageRecord
        val pathLayout = SandboxPathLayout(request.sandboxRoot)
        val sharedLibraryJars = sharedLibraryJarProvider().filter { it.isNotBlank() }.distinct()
        val appInfo = buildGuestApplicationInfo(request, pathLayout, sharedLibraryJars)

        record.allApkPaths()
            .filter { it.isNotBlank() }
            .forEach { path -> File(path).takeIf(File::isFile)?.setReadOnly() }

        // Mirror AOSP handleBindApplication: sync TMPDIR and clear host Application state before guest code runs.
        appInfo.dataDir?.takeIf { it.isNotBlank() }?.let { dir ->
            runCatching { android.system.Os.setenv("TMPDIR", "$dir/cache", true) }
        }
        stateBinder.clearHostApplicationState()

        val rawLoadedApk = when (val rawResult = frameworkBridge.createRawLoadedApk(appInfo)) {
            is AppResult.Success -> rawResult.data
            is AppResult.Failure -> null
        }
        if (rawLoadedApk != null) {
            val aospEnv = tryBuildWithAospLoadedApk(request, appInfo, rawLoadedApk)
            if (aospEnv != null) return aospEnv
        }

        return buildWithFallbackPathClassLoader(request, appInfo, sharedLibraryJars, rawLoadedApk)
    }

    private fun buildGuestApplicationInfo(
        request: GuestBootstrapRequest,
        pathLayout: SandboxPathLayout,
        sharedLibraryJars: List<String>,
    ): ApplicationInfo {
        val record = request.packageRecord
        return SandboxVirtualPackageDelegate(
            packageStore = packageStore,
            resolver = componentResolver,
            pathLayout = pathLayout,
            userId = record.userId,
            hostUid = request.hostUid,
            stealthPolicy = request.stealthPolicy,
            packageSignature = request.packageSignature,
            hiddenPackageNames = request.hiddenPackageNames,
            hostPackageName = request.hostPackageName,
            activeGuestPackageName = record.packageName,
        ).toApplicationInfo(record, includeMetaData = false).apply {
            processName = request.resolvedProcessName
            if (sharedLibraryJars.isNotEmpty()) {
                val merged = (sharedLibraryFiles?.toList().orEmpty() + sharedLibraryJars).distinct()
                sharedLibraryFiles = merged.toTypedArray()
            }
        }
    }

    private fun tryBuildWithAospLoadedApk(
        request: GuestBootstrapRequest,
        appInfo: ApplicationInfo,
        loadedApk: Any,
    ): AppResult<GuestEnvironment>? {
        val record = request.packageRecord
        val regResult = stateBinder.bindLoadedApkRegistration(
            loadedApk = loadedApk,
            applicationInfo = appInfo,
            processName = request.resolvedProcessName,
        )
        if (regResult is AppResult.Failure) return regResult

        val clResult = frameworkBridge.resolveLoadedApkClassLoader(loadedApk, record.nativeLibDir)
        val classLoader = (clResult as? AppResult.Success)?.data ?: return null
        Thread.currentThread().contextClassLoader = classLoader

        val factory = frameworkBridge.readLoadedApkAppComponentFactory(loadedApk)
            ?: instantiateAppComponentFactory(record.appComponentFactory, classLoader)?.also { created ->
                stateBinder.updateLoadedApkAppComponentFactory(loadedApk, created)
            }
        logger.i(
            TAG,
            "Resolved AOSP LoadedApk ClassLoader",
            mapOf(
                "packageName" to record.packageName,
                "classLoader" to classLoader.javaClass.name,
                "factory" to (factory?.javaClass?.name ?: "none"),
            ),
        )
        return buildContextAndEnvironment(record, appInfo, classLoader, loadedApk, factory)
    }

    private fun buildWithFallbackPathClassLoader(
        request: GuestBootstrapRequest,
        appInfo: ApplicationInfo,
        sharedLibraryJars: List<String>,
        existingLoadedApk: Any?,
    ): AppResult<GuestEnvironment> {
        val record = request.packageRecord
        val baseDexEntries = if (request.stealthPolicy.isCodePathSpoofingActive) {
            buildList {
                appInfo.sourceDir?.takeIf { it.isNotBlank() }?.let(::add)
                appInfo.splitSourceDirs?.filter { it.isNotBlank() }?.let(::addAll)
            }.ifEmpty { record.allApkPaths() }
        } else {
            record.allApkPaths()
        }
        val dexPath = (baseDexEntries + sharedLibraryJars).distinct().joinToString(separator = File.pathSeparator)
        val parentLoader = hostContext.classLoader?.parent ?: ClassLoader.getSystemClassLoader()
        val baseClassLoader = frameworkBridge.createClassLoader(dexPath, record.nativeLibDir, parentLoader)

        val loadedApk = if (existingLoadedApk != null) {
            existingLoadedApk
        } else {
            when (val loadedApkResult = frameworkBridge.createLoadedApk(appInfo, baseClassLoader)) {
                is AppResult.Failure -> return loadedApkResult
                is AppResult.Success -> loadedApkResult.data
            }
        }
        val bindResult = stateBinder.bindLoadedApkState(
            loadedApk = loadedApk,
            applicationInfo = appInfo,
            classLoader = baseClassLoader,
            processName = request.resolvedProcessName,
        )
        if (bindResult is AppResult.Failure) return bindResult
        Thread.currentThread().contextClassLoader = baseClassLoader

        val factory = instantiateAppComponentFactory(record.appComponentFactory, baseClassLoader)
        stateBinder.updateLoadedApkAppComponentFactory(loadedApk, factory)
        val classLoader = resolveFactoryClassLoader(factory, baseClassLoader, appInfo)
        if (classLoader !== baseClassLoader) {
            stateBinder.updateLoadedApkClassLoader(loadedApk, classLoader)
            Thread.currentThread().contextClassLoader = classLoader
        }
        return buildContextAndEnvironment(record, appInfo, classLoader, loadedApk, factory)
    }

    private fun buildContextAndEnvironment(
        record: VirtualPackageRecord,
        appInfo: ApplicationInfo,
        classLoader: ClassLoader,
        loadedApk: Any?,
        factory: AppComponentFactory?,
    ): AppResult<GuestEnvironment> =
        when (val ctxResult = frameworkBridge.createIsolatedContext(loadedApk, hostContext)) {
            is AppResult.Failure -> ctxResult

            is AppResult.Success -> {
                GuestContextIdentityPatcher.patchContext(
                    context = ctxResult.data,
                    hostPackageName = hostContext.packageName,
                    hostUid = appInfo.uid,
                )
                AppResult.Success(
                    GuestEnvironment(
                        packageRecord = record,
                        applicationInfo = appInfo,
                        classLoader = classLoader,
                        loadedApk = loadedApk,
                        guestContext = ctxResult.data,
                        appComponentFactory = factory,
                    ),
                )
            }
        }

    private fun resolveFactoryClassLoader(
        factory: AppComponentFactory?,
        baseClassLoader: ClassLoader,
        appInfo: ApplicationInfo,
    ): ClassLoader {
        if (factory == null) return baseClassLoader
        return when (val result = runCatchingResult { factory.instantiateClassLoader(baseClassLoader, appInfo) }) {
            is AppResult.Success -> result.data

            is AppResult.Failure -> {
                logger.w(
                    TAG,
                    "AppComponentFactory.instantiateClassLoader failed for ${appInfo.packageName}",
                    mapOf("cause" to (result.error.cause?.message ?: result.error.message)),
                )
                baseClassLoader
            }
        }
    }

    private fun instantiateAppComponentFactory(className: String?, classLoader: ClassLoader): AppComponentFactory? {
        if (className.isNullOrBlank()) return null
        return when (
            val result = runCatchingResult {
                val clazz = classLoader.loadClass(className)
                val ctor = clazz.getDeclaredConstructor()
                ctor.isAccessible = true
                ctor.newInstance() as? AppComponentFactory
            }
        ) {
            is AppResult.Success -> result.data

            is AppResult.Failure -> {
                logger.w(
                    TAG,
                    "Failed to instantiate AppComponentFactory $className",
                    mapOf("cause" to (result.error.cause?.message ?: result.error.message)),
                )
                null
            }
        }
    }

    companion object {
        private const val TAG = "ModLab:GuestEnvBuilder"
        internal val STANDARD_FRAMEWORK_SHARED_JARS = listOf(
            "/system/framework/org.apache.http.legacy.jar",
        )

        internal fun defaultFrameworkSharedLibraryJars(
            fileExists: (String) -> Boolean = { path -> File(path).isFile },
        ): List<String> = STANDARD_FRAMEWORK_SHARED_JARS.filter(fileExists)
    }
}
