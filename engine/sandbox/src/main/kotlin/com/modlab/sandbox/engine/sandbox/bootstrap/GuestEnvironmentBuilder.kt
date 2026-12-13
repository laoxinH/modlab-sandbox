package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.AppComponentFactory
import android.content.Context
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.SandboxVirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import dalvik.system.PathClassLoader
import java.io.File

/**
 * Abstraction for creating the guest [ClassLoader], `LoadedApk`, and isolated `ContextImpl` on Android 15+.
 */
interface GuestFrameworkBridge {
    fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader

    fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?>

    fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context>
}

class AndroidGuestFrameworkBridge(private val reflector: HiddenApiReflector = HiddenApiReflector()) :
    GuestFrameworkBridge {
    override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
        dexPath.split(File.pathSeparatorChar)
            .filter { it.isNotBlank() && !it.startsWith("/system/") }
            .forEach { path -> File(path).takeIf(File::isFile)?.setReadOnly() }
        return PathClassLoader(dexPath, nativeLibDir, parent)
    }

    override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> =
        runCatchingResult(
            errorMapper = { cause ->
                EngineError.Process(
                    slotIndex = null,
                    packageName = applicationInfo.packageName,
                    code = CODE_LOADED_APK_FAILED,
                    message = "Failed to build LoadedApk for ${applicationInfo.packageName}: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            val activityThread = resolveCurrentActivityThread()
            val compatInfoClass = loadClassOrThrow(COMPAT_INFO_CLASS)
            val defaultCompat = readFieldOrThrow(compatInfoClass, "DEFAULT_COMPATIBILITY_INFO", null)
            val method = resolveMethodOrThrow(
                activityThread.javaClass,
                "getPackageInfoNoCheck",
                ApplicationInfo::class.java,
                compatInfoClass,
            )
            val loadedApk = invokeOrThrow(method, activityThread, applicationInfo, defaultCompat)
            if (loadedApk != null) {
                injectClassLoaderIntoLoadedApk(loadedApk, classLoader)
            }
            loadedApk
        }

    override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> {
        if (loadedApk == null) {
            return AppResult.Success(hostContext)
        }
        return runCatchingResult(
            errorMapper = { cause ->
                EngineError.Process(
                    slotIndex = null,
                    packageName = hostContext.packageName,
                    code = CODE_CONTEXT_IMPL_FAILED,
                    message = "Failed to build isolated ContextImpl: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            val activityThread = resolveCurrentActivityThread()
            val contextImplClass = loadClassOrThrow(CONTEXT_IMPL_CLASS)
            val method = resolveMethodOrThrow(
                contextImplClass,
                "createAppContext",
                activityThread.javaClass,
                loadedApk.javaClass,
            )
            val created = invokeOrThrow(method, null, activityThread, loadedApk) as? Context
            created ?: hostContext
        }
    }

    private fun injectClassLoaderIntoLoadedApk(loadedApk: Any, classLoader: ClassLoader) {
        val fieldResult = reflector.findField(loadedApk.javaClass, "mClassLoader")
        if (fieldResult is AppResult.Success) {
            reflector.setFieldValue(fieldResult.data, loadedApk, classLoader)
        }
    }

    private fun resolveCurrentActivityThread(): Any {
        val atClass = loadClassOrThrow(ACTIVITY_THREAD_CLASS)
        val currentMethod = resolveMethodOrThrow(atClass, "currentActivityThread")
        return invokeOrThrow(currentMethod, null)
            ?: throw IllegalStateException("ActivityThread.currentActivityThread() returned null")
    }

    private fun loadClassOrThrow(name: String): Class<*> = when (val result = reflector.findClass(name)) {
        is AppResult.Success -> result.data
        is AppResult.Failure -> throw IllegalStateException(result.error.message, result.error.cause)
    }

    private fun resolveMethodOrThrow(clazz: Class<*>, name: String, vararg params: Class<*>): java.lang.reflect.Method =
        when (val result = reflector.findMethod(clazz, name, *params)) {
            is AppResult.Success -> result.data
            is AppResult.Failure -> throw IllegalStateException(result.error.message, result.error.cause)
        }

    private fun readFieldOrThrow(clazz: Class<*>, name: String, receiver: Any?): Any? =
        when (val fieldResult = reflector.findField(clazz, name)) {
            is AppResult.Failure -> throw IllegalStateException(fieldResult.error.message, fieldResult.error.cause)

            is AppResult.Success -> when (val valueResult = reflector.getFieldValue(fieldResult.data, receiver)) {
                is AppResult.Success -> valueResult.data
                is AppResult.Failure -> throw IllegalStateException(valueResult.error.message, valueResult.error.cause)
            }
        }

    private fun invokeOrThrow(method: java.lang.reflect.Method, receiver: Any?, vararg args: Any?): Any? =
        when (val result = reflector.invokeMethod(method, receiver, *args)) {
            is AppResult.Success -> result.data
            is AppResult.Failure -> throw IllegalStateException(result.error.message, result.error.cause)
        }

    companion object {
        const val CODE_LOADED_APK_FAILED = "ENG_PROC_LOADED_APK"
        const val CODE_CONTEXT_IMPL_FAILED = "ENG_PROC_CONTEXT_IMPL"
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
        private const val COMPAT_INFO_CLASS = "android.content.res.CompatibilityInfo"
        private const val CONTEXT_IMPL_CLASS = "android.app.ContextImpl"
    }
}

/**
 * Step 4 implementation: builds guest `PathClassLoader`, `LoadedApk`, and isolated `ContextImpl`.
 */
class DefaultGuestEnvironmentBuilder(
    private val hostContext: Context,
    private val packageStore: VirtualPackageStore,
    private val componentResolver: VirtualComponentResolver,
    private val frameworkBridge: GuestFrameworkBridge = AndroidGuestFrameworkBridge(),
    private val stateBinder: ActivityThreadStateBinder = ActivityThreadStateBinder(),
    private val sharedLibraryJarProvider: () -> List<String> = ::defaultFrameworkSharedLibraryJars,
) : GuestEnvironmentBuilder {
    override fun buildEnvironment(request: GuestBootstrapRequest): AppResult<GuestEnvironment> {
        val record = request.packageRecord
        val pathLayout = SandboxPathLayout(request.sandboxRoot)
        val sharedLibraryJars = sharedLibraryJarProvider().filter { it.isNotBlank() }.distinct()
        val appInfo = SandboxVirtualPackageDelegate(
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

        record.allApkPaths()
            .filter { it.isNotBlank() }
            .forEach { path -> File(path).takeIf(File::isFile)?.setReadOnly() }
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
        val factory = instantiateAppComponentFactory(record.appComponentFactory, baseClassLoader)
        val classLoader = resolveFactoryClassLoader(factory, baseClassLoader, appInfo)

        return when (val loadedApkResult = frameworkBridge.createLoadedApk(appInfo, classLoader)) {
            is AppResult.Failure -> loadedApkResult

            is AppResult.Success -> finalizeEnvironment(
                record = record,
                targetProcessName = request.resolvedProcessName,
                appInfo = appInfo,
                classLoader = classLoader,
                loadedApk = loadedApkResult.data,
                appComponentFactory = factory,
            )
        }
    }

    private fun finalizeEnvironment(
        record: com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord,
        targetProcessName: String,
        appInfo: ApplicationInfo,
        classLoader: ClassLoader,
        loadedApk: Any?,
        appComponentFactory: AppComponentFactory?,
    ): AppResult<GuestEnvironment> {
        val bindResult = stateBinder.bindLoadedApkState(
            loadedApk = loadedApk,
            applicationInfo = appInfo,
            classLoader = classLoader,
            processName = targetProcessName,
            appComponentFactory = appComponentFactory,
        )
        if (bindResult is AppResult.Failure) return bindResult
        return when (val ctxResult = frameworkBridge.createIsolatedContext(loadedApk, hostContext)) {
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
                        appComponentFactory = appComponentFactory,
                    ),
                )
            }
        }
    }

    private fun resolveFactoryClassLoader(
        factory: AppComponentFactory?,
        baseClassLoader: ClassLoader,
        appInfo: ApplicationInfo,
    ): ClassLoader {
        if (factory == null) return baseClassLoader
        return runCatchingResult {
            factory.instantiateClassLoader(baseClassLoader, appInfo)
        }.let { result -> (result as? AppResult.Success)?.data ?: baseClassLoader }
    }

    private fun instantiateAppComponentFactory(className: String?, classLoader: ClassLoader): AppComponentFactory? {
        if (className.isNullOrBlank()) return null
        return runCatchingResult {
            val clazz = classLoader.loadClass(className)
            val ctor = clazz.getDeclaredConstructor()
            ctor.isAccessible = true
            ctor.newInstance() as? AppComponentFactory
        }.let { result -> (result as? AppResult.Success)?.data }
    }

    companion object {
        internal val STANDARD_FRAMEWORK_SHARED_JARS = listOf(
            "/system/framework/org.apache.http.legacy.jar",
        )

        internal fun defaultFrameworkSharedLibraryJars(
            fileExists: (String) -> Boolean = { path -> File(path).isFile },
        ): List<String> = STANDARD_FRAMEWORK_SHARED_JARS.filter(fileExists)
    }
}
