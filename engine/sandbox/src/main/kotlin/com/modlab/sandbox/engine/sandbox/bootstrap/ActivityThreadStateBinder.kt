package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.ProviderInfo
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import java.lang.ref.WeakReference

/**
 * Low-level reflection adapter for binding guest `LoadedApk` and [Application] state into
 * Android 15+ `ActivityThread` internals so `performLaunchActivity` resolves guest classes & resources.
 */
interface ActivityThreadBindingAdapter {
    fun registerLoadedApkInPackages(packageName: String, loadedApk: Any): AppResult<Unit>

    fun updateLoadedApkFields(
        loadedApk: Any,
        applicationInfo: ApplicationInfo,
        classLoader: ClassLoader,
    ): AppResult<Unit>

    fun updateLoadedApkClassLoader(loadedApk: Any, classLoader: ClassLoader): AppResult<Unit> = AppResult.Success(Unit)

    fun updateLoadedApkAppComponentFactory(loadedApk: Any, appComponentFactory: Any?): AppResult<Unit> =
        AppResult.Success(Unit)

    fun updateBoundApplication(loadedApk: Any, applicationInfo: ApplicationInfo, processName: String): AppResult<Unit>

    fun updateBoundApplicationProviders(providers: List<ProviderInfo>): AppResult<Unit> = AppResult.Success(Unit)

    fun readBoundApplicationProviders(): List<ProviderInfo>? = null

    fun bindLoadedApkApplication(loadedApk: Any, application: Application): AppResult<Unit>

    fun readLoadedApkApplication(loadedApk: Any?): Application? = null

    fun bindActivityThreadApplication(application: Application): AppResult<Unit>

    fun clearActivityThreadInitialApplication(): AppResult<Unit> = AppResult.Success(Unit)

    fun clearActivityThreadAllApplications(): AppResult<Unit> = AppResult.Success(Unit)

    fun readActivityThreadInitialApplication(): Application? = null

    fun bindOuterContext(guestContext: Context, application: Application): AppResult<Unit>
}

class AndroidActivityThreadBindingAdapter(private val reflector: HiddenApiReflector = HiddenApiReflector()) :
    ActivityThreadBindingAdapter {
    @Suppress("UNCHECKED_CAST")
    override fun registerLoadedApkInPackages(packageName: String, loadedApk: Any): AppResult<Unit> =
        runBinding(packageName, CODE_BIND_MPACKAGES) {
            val activityThread = currentActivityThread()
            val packages = readField(activityThread, "mPackages") as? MutableMap<String, WeakReference<Any>>
                ?: throw IllegalStateException("ActivityThread.mPackages is null or not a Map")
            packages[packageName] = WeakReference(loadedApk)
        }

    override fun updateLoadedApkFields(
        loadedApk: Any,
        applicationInfo: ApplicationInfo,
        classLoader: ClassLoader,
    ): AppResult<Unit> = runBinding(applicationInfo.packageName, CODE_BIND_LOADED_APK) {
        writeFieldIfPresent(loadedApk, "mClassLoader", classLoader)
        writeFieldIfPresent(loadedApk, "mDefaultClassLoader", classLoader)
        writeFieldIfPresent(loadedApk, "mBaseClassLoader", classLoader)
        writeFieldIfPresent(loadedApk, "mApplicationInfo", applicationInfo)
        applicationInfo.sourceDir?.let { writeFieldIfPresent(loadedApk, "mAppDir", it) }
        applicationInfo.publicSourceDir?.let { writeFieldIfPresent(loadedApk, "mResDir", it) }
        applicationInfo.dataDir?.let { writeFieldIfPresent(loadedApk, "mDataDir", it) }
    }

    override fun updateLoadedApkClassLoader(loadedApk: Any, classLoader: ClassLoader): AppResult<Unit> =
        runBinding(UNKNOWN_PKG, CODE_BIND_LOADED_APK) {
            writeFieldIfPresent(loadedApk, "mClassLoader", classLoader)
        }

    override fun updateLoadedApkAppComponentFactory(loadedApk: Any, appComponentFactory: Any?): AppResult<Unit> =
        if (appComponentFactory == null) {
            AppResult.Success(Unit)
        } else {
            runBinding(UNKNOWN_PKG, CODE_BIND_LOADED_APK) {
                writeFieldIfPresent(loadedApk, "mAppComponentFactory", appComponentFactory)
            }
        }

    override fun updateBoundApplication(
        loadedApk: Any,
        applicationInfo: ApplicationInfo,
        processName: String,
    ): AppResult<Unit> = runBinding(applicationInfo.packageName, CODE_BIND_APP_DATA) {
        val activityThread = currentActivityThread()
        val boundApp = readField(activityThread, "mBoundApplication") ?: return@runBinding
        writeFieldIfPresent(boundApp, "info", loadedApk)
        writeFieldIfPresent(boundApp, "appInfo", applicationInfo)
        writeFieldIfPresent(boundApp, "processName", processName)
        updateRuntimeProcessName(processName)
    }

    internal fun updateRuntimeProcessName(processName: String, processClassName: String = PROCESS_CLASS) {
        if (processName.isBlank()) return
        val processClass = (reflector.findClass(processClassName) as? AppResult.Success)?.data ?: return
        val setArgV0 = (reflector.findMethod(processClass, "setArgV0", String::class.java) as? AppResult.Success)?.data
        if (setArgV0 != null) {
            reflector.invokeMethod(setArgV0, null, processName)
        }
        val processNameField = (reflector.findField(processClass, "sProcessName") as? AppResult.Success)?.data
        if (processNameField != null) {
            reflector.setFieldValue(processNameField, null, processName)
        }
    }

    override fun updateBoundApplicationProviders(providers: List<ProviderInfo>): AppResult<Unit> =
        runBinding(UNKNOWN_PKG, CODE_BIND_APP_DATA) {
            val activityThread = currentActivityThread()
            val boundApp = readField(activityThread, "mBoundApplication") ?: return@runBinding
            writeFieldIfPresent(boundApp, "providers", ArrayList(providers))
        }

    @Suppress("UNCHECKED_CAST")
    override fun readBoundApplicationProviders(): List<ProviderInfo>? = runCatching {
        val activityThread = currentActivityThread()
        val boundApp = readField(activityThread, "mBoundApplication") ?: return@runCatching null
        (readField(boundApp, "providers") as? List<ProviderInfo>)?.toList()
    }.getOrNull()

    override fun bindLoadedApkApplication(loadedApk: Any, application: Application): AppResult<Unit> =
        runBinding(safePackageName(application), CODE_BIND_APP_REF) {
            writeFieldIfPresent(loadedApk, "mApplication", application)
        }

    override fun readLoadedApkApplication(loadedApk: Any?): Application? = if (loadedApk == null) {
        null
    } else {
        runCatching { readField(loadedApk, "mApplication") as? Application }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bindActivityThreadApplication(application: Application): AppResult<Unit> =
        runBinding(safePackageName(application), CODE_BIND_INITIAL_APP) {
            val activityThread = currentActivityThread()
            writeFieldIfPresent(activityThread, "mInitialApplication", application)
            val allApps = readField(activityThread, "mAllApplications") as? MutableList<Application>
            if (allApps != null && allApps.none { existing -> existing === application }) {
                allApps.add(application)
            }
        }

    override fun clearActivityThreadInitialApplication(): AppResult<Unit> =
        runBinding(UNKNOWN_PKG, CODE_BIND_INITIAL_APP) {
            val activityThread = currentActivityThread()
            writeFieldIfPresent(activityThread, "mInitialApplication", null)
        }

    @Suppress("UNCHECKED_CAST")
    override fun clearActivityThreadAllApplications(): AppResult<Unit> =
        runBinding(UNKNOWN_PKG, CODE_BIND_INITIAL_APP) {
            val activityThread = currentActivityThread()
            val allApps = readField(activityThread, "mAllApplications") as? MutableList<Application>
            allApps?.clear()
        }

    override fun readActivityThreadInitialApplication(): Application? = runCatching {
        readField(currentActivityThread(), "mInitialApplication") as? Application
    }.getOrNull()

    override fun bindOuterContext(guestContext: Context, application: Application): AppResult<Unit> =
        runBinding(safePackageName(application, guestContext), CODE_BIND_OUTER_CTX) {
            val method = reflector.findMethod(guestContext.javaClass, "setOuterContext", Context::class.java)
            if (method is AppResult.Success) {
                reflector.invokeMethod(method.data, guestContext, application)
            } else {
                writeFieldIfPresent(guestContext, "mOuterContext", application)
            }
        }

    private fun safePackageName(application: Application, fallbackContext: Context? = null): String =
        runCatching { application.baseContext?.packageName }.getOrNull()
            ?: runCatching { fallbackContext?.packageName }.getOrNull()
            ?: UNKNOWN_PKG

    private fun currentActivityThread(): Any {
        val atClass = unwrapOrThrow(reflector.findClass(ACTIVITY_THREAD_CLASS))
        val method = unwrapOrThrow(reflector.findMethod(atClass, "currentActivityThread"))
        return unwrapOrThrow(reflector.invokeMethod(method, null))
            ?: throw IllegalStateException("ActivityThread.currentActivityThread() returned null")
    }

    private fun <T> unwrapOrThrow(result: AppResult<T>): T = when (result) {
        is AppResult.Success -> result.data
        is AppResult.Failure -> throw IllegalStateException(result.error.message, result.error.cause)
    }

    private fun readField(target: Any, fieldName: String): Any? {
        val field = (reflector.findField(target.javaClass, fieldName) as? AppResult.Success)?.data ?: return null
        return (reflector.getFieldValue(field, target) as? AppResult.Success)?.data
    }

    private fun writeFieldIfPresent(target: Any, fieldName: String, value: Any?) {
        val field = (reflector.findField(target.javaClass, fieldName) as? AppResult.Success)?.data ?: return
        val writeRes = reflector.setFieldValue(field, target, value)
        if (writeRes is AppResult.Failure) {
            throw IllegalStateException(writeRes.error.message, writeRes.error.cause)
        }
    }

    private inline fun runBinding(packageName: String, code: String, block: () -> Unit): AppResult<Unit> =
        runCatchingResult(
            errorMapper = { cause ->
                EngineError.Process(
                    slotIndex = null,
                    packageName = packageName,
                    code = code,
                    message = "Failed to bind ActivityThread state ($code) for $packageName: ${cause.message}",
                    cause = cause,
                )
            },
            block = block,
        )

    companion object {
        const val CODE_BIND_MPACKAGES = "ENG_PROC_BIND_MPACKAGES"
        const val CODE_BIND_LOADED_APK = "ENG_PROC_BIND_LOADED_APK"
        const val CODE_BIND_APP_DATA = "ENG_PROC_BIND_BOUND_APP"
        const val CODE_BIND_APP_REF = "ENG_PROC_BIND_LOADED_APP"
        const val CODE_BIND_INITIAL_APP = "ENG_PROC_BIND_INITIAL_APP"
        const val CODE_BIND_OUTER_CTX = "ENG_PROC_BIND_OUTER_CTX"
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
        private const val PROCESS_CLASS = "android.os.Process"
        private const val UNKNOWN_PKG = "unknown"
    }
}

/**
 * Coordinates Step 4 (`LoadedApk` registration) and Step 6 (`Application` registration) bindings
 * against `ActivityThread` so `performLaunchActivity` loads guest Activities with the guest ClassLoader.
 */
class ActivityThreadStateBinder(
    private val adapter: ActivityThreadBindingAdapter = AndroidActivityThreadBindingAdapter(),
) {
    fun bindLoadedApkState(
        loadedApk: Any?,
        applicationInfo: ApplicationInfo,
        classLoader: ClassLoader,
        processName: String = applicationInfo.processName ?: applicationInfo.packageName,
        appComponentFactory: Any? = null,
    ): AppResult<Unit> = if (loadedApk == null) {
        AppResult.Success(Unit)
    } else {
        when (val fieldsResult = adapter.updateLoadedApkFields(loadedApk, applicationInfo, classLoader)) {
            is AppResult.Failure -> fieldsResult

            is AppResult.Success -> {
                if (appComponentFactory != null) {
                    adapter.updateLoadedApkAppComponentFactory(loadedApk, appComponentFactory)
                }
                when (
                    val packagesResult = adapter.registerLoadedApkInPackages(applicationInfo.packageName, loadedApk)
                ) {
                    is AppResult.Failure -> packagesResult
                    is AppResult.Success -> adapter.updateBoundApplication(loadedApk, applicationInfo, processName)
                }
            }
        }
    }

    fun bindLoadedApkRegistration(
        loadedApk: Any?,
        applicationInfo: ApplicationInfo,
        processName: String = applicationInfo.processName ?: applicationInfo.packageName,
    ): AppResult<Unit> = if (loadedApk == null) {
        AppResult.Success(Unit)
    } else {
        when (val packagesResult = adapter.registerLoadedApkInPackages(applicationInfo.packageName, loadedApk)) {
            is AppResult.Failure -> packagesResult
            is AppResult.Success -> adapter.updateBoundApplication(loadedApk, applicationInfo, processName)
        }
    }

    fun updateLoadedApkClassLoader(loadedApk: Any?, classLoader: ClassLoader): AppResult<Unit> =
        if (loadedApk == null) AppResult.Success(Unit) else adapter.updateLoadedApkClassLoader(loadedApk, classLoader)

    fun updateLoadedApkAppComponentFactory(loadedApk: Any?, appComponentFactory: Any?): AppResult<Unit> =
        if (loadedApk == null || appComponentFactory == null) {
            AppResult.Success(Unit)
        } else {
            adapter.updateLoadedApkAppComponentFactory(loadedApk, appComponentFactory)
        }

    fun clearInitialApplication(): AppResult<Unit> = adapter.clearActivityThreadInitialApplication()

    fun clearHostApplicationState(): AppResult<Unit> {
        val initialRes = adapter.clearActivityThreadInitialApplication()
        if (initialRes is AppResult.Failure) return initialRes
        return adapter.clearActivityThreadAllApplications()
    }

    fun updateBoundApplicationProviders(providers: List<ProviderInfo>): AppResult<Unit> =
        adapter.updateBoundApplicationProviders(providers)

    fun readBoundApplicationProviders(): List<ProviderInfo>? = adapter.readBoundApplicationProviders()

    fun currentLoadedApkApplication(loadedApk: Any?): Application? = adapter.readLoadedApkApplication(loadedApk)

    fun currentInitialApplication(): Application? = adapter.readActivityThreadInitialApplication()

    fun restoreInitialApplication(application: Application?): AppResult<Unit> =
        if (application == null) AppResult.Success(Unit) else adapter.bindActivityThreadApplication(application)

    fun bindApplicationState(loadedApk: Any?, application: Application, guestContext: Context): AppResult<Unit> {
        if (loadedApk != null) {
            val loadedAppResult = adapter.bindLoadedApkApplication(loadedApk, application)
            if (loadedAppResult is AppResult.Failure) return loadedAppResult
        }
        val outerResult = adapter.bindOuterContext(guestContext, application)
        if (outerResult is AppResult.Failure) return outerResult
        return adapter.bindActivityThreadApplication(application)
    }
}
