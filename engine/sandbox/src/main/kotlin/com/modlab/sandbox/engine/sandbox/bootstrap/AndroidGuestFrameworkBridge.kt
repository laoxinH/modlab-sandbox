package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.AppComponentFactory
import android.content.Context
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import dalvik.system.BaseDexClassLoader
import dalvik.system.PathClassLoader
import java.io.File

class AndroidGuestFrameworkBridge(private val reflector: HiddenApiReflector = HiddenApiReflector()) :
    GuestFrameworkBridge {
    override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
        dexPath.split(File.pathSeparatorChar)
            .filter { it.isNotBlank() && !isReadOnlySystemPartitionPath(it) }
            .forEach { path -> File(path).takeIf(File::isFile)?.setReadOnly() }
        return PathClassLoader(dexPath, nativeLibDir, parent)
    }

    override fun createRawLoadedApk(applicationInfo: ApplicationInfo): AppResult<Any?> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Process(
                slotIndex = null,
                packageName = applicationInfo.packageName,
                code = CODE_LOADED_APK_FAILED,
                message = "Failed to build raw LoadedApk for ${applicationInfo.packageName}: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val activityThread = resolveCurrentActivityThread()
        ensureHasCodeFlag(applicationInfo)
        val compatInfoClass = loadClassOrThrow(COMPAT_INFO_CLASS)
        val defaultCompat = readFieldOrThrow(compatInfoClass, "DEFAULT_COMPATIBILITY_INFO", null)
        val method = resolveMethodOrThrow(
            activityThread.javaClass,
            "getPackageInfoNoCheck",
            ApplicationInfo::class.java,
            compatInfoClass,
        )
        invokeOrThrow(method, activityThread, applicationInfo, defaultCompat)?.also(::ensureIncludeCodeEnabled)
    }

    override fun resolveLoadedApkClassLoader(loadedApk: Any, nativeLibDir: String): AppResult<ClassLoader?> =
        runCatchingResult(
            errorMapper = { cause ->
                EngineError.Process(
                    slotIndex = null,
                    packageName = loadedApk.javaClass.simpleName,
                    code = CODE_LOADED_APK_CLASSLOADER_FAILED,
                    message = "Failed to resolve AOSP LoadedApk ClassLoader: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            val appInfoField = (
                reflector.findField(
                    loadedApk.javaClass,
                    "mApplicationInfo",
                ) as? AppResult.Success
                )?.data
            val appInfo = appInfoField?.let {
                (reflector.getFieldValue(it, loadedApk) as? AppResult.Success)?.data as? ApplicationInfo
            }
            if (appInfo != null) {
                ensureHasCodeFlag(appInfo)
            }
            ensureIncludeCodeEnabled(loadedApk)
            val originalNativeLibDir = appInfo?.nativeLibraryDir
            if (nativeLibDir.isNotBlank()) {
                val libDirField = reflector.findField(loadedApk.javaClass, "mLibDir")
                if (libDirField is AppResult.Success) {
                    reflector.setFieldValue(libDirField.data, loadedApk, nativeLibDir)
                }
                if (appInfo != null && originalNativeLibDir != nativeLibDir) {
                    appInfo.nativeLibraryDir = nativeLibDir
                }
            }
            try {
                val getClassLoaderMethod = resolveMethodOrThrow(loadedApk.javaClass, "getClassLoader")
                invokeOrThrow(getClassLoaderMethod, loadedApk) as? ClassLoader
            } finally {
                if (appInfo != null && originalNativeLibDir != null &&
                    appInfo.nativeLibraryDir != originalNativeLibDir
                ) {
                    appInfo.nativeLibraryDir = originalNativeLibDir
                }
            }
        }

    override fun hasLoadedDexCode(classLoader: ClassLoader): Boolean =
        hasLoadedDexCodeInChain(classLoader) { loader -> loader is BaseDexClassLoader }

    internal fun hasLoadedDexCodeInChain(classLoader: ClassLoader, isDexLoader: (ClassLoader) -> Boolean): Boolean {
        var current: ClassLoader? = classLoader
        var foundDexLoader = false
        var hasCode = false
        while (current != null && isDexLoader(current)) {
            foundDexLoader = true
            if (hasNonEmptyDexElements(current)) {
                hasCode = true
                break
            }
            current = current.parent
        }
        return !foundDexLoader || hasCode
    }

    internal fun hasNonEmptyDexElements(classLoader: Any): Boolean {
        val pathListField = (reflector.findField(classLoader.javaClass, "pathList") as? AppResult.Success)?.data
        val dexElements = pathListField?.let { field ->
            val pathList = (reflector.getFieldValue(field, classLoader) as? AppResult.Success)?.data
                ?: return false
            val elementsField = (reflector.findField(pathList.javaClass, "dexElements") as? AppResult.Success)?.data
            elementsField?.let {
                (reflector.getFieldValue(it, pathList) as? AppResult.Success)?.data as? Array<*>
            }
        }
        return dexElements?.isNotEmpty() ?: true
    }

    private fun ensureHasCodeFlag(applicationInfo: ApplicationInfo) {
        if (!applicationInfo.sourceDir.isNullOrBlank() || !applicationInfo.className.isNullOrBlank()) {
            applicationInfo.flags = applicationInfo.flags or ApplicationInfo.FLAG_HAS_CODE
        }
    }

    internal fun ensureIncludeCodeEnabled(loadedApk: Any) {
        val field = (reflector.findField(loadedApk.javaClass, "mIncludeCode") as? AppResult.Success)?.data ?: return
        val current = (reflector.getFieldValue(field, loadedApk) as? AppResult.Success)?.data as? Boolean
        if (current == false) {
            reflector.setFieldValue(field, loadedApk, true)
        }
    }

    override fun readLoadedApkAppComponentFactory(loadedApk: Any): AppComponentFactory? {
        val methodRes = reflector.findMethod(loadedApk.javaClass, "getAppFactory")
        if (methodRes is AppResult.Success) {
            val factory = (reflector.invokeMethod(methodRes.data, loadedApk) as? AppResult.Success)?.data
            if (factory is AppComponentFactory) return factory
        }
        val fieldRes = reflector.findField(loadedApk.javaClass, "mAppComponentFactory")
        if (fieldRes is AppResult.Success) {
            val factory = (reflector.getFieldValue(fieldRes.data, loadedApk) as? AppResult.Success)?.data
            if (factory is AppComponentFactory) return factory
        }
        return null
    }

    override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> =
        when (val rawResult = createRawLoadedApk(applicationInfo)) {
            is AppResult.Failure -> rawResult

            is AppResult.Success -> {
                rawResult.data?.let { injectClassLoaderIntoLoadedApk(it, classLoader) }
                rawResult
            }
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
        const val CODE_LOADED_APK_CLASSLOADER_FAILED = "ENG_PROC_LOADED_APK_CL"
        const val CODE_CONTEXT_IMPL_FAILED = "ENG_PROC_CONTEXT_IMPL"
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
        private const val COMPAT_INFO_CLASS = "android.content.res.CompatibilityInfo"
        private const val CONTEXT_IMPL_CLASS = "android.app.ContextImpl"
        private val READ_ONLY_SYSTEM_PREFIXES = listOf(
            "/system/",
            "/system_ext/",
            "/product/",
            "/vendor/",
            "/apex/",
        )

        internal fun isReadOnlySystemPartitionPath(path: String): Boolean =
            READ_ONLY_SYSTEM_PREFIXES.any { prefix -> path.startsWith(prefix) }
    }
}
