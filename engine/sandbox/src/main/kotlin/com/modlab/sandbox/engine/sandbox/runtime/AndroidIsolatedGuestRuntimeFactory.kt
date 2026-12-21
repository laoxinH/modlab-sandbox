package com.modlab.sandbox.engine.sandbox.runtime

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.IBinder
import android.os.Process
import com.modlab.sandbox.core.common.logging.AndroidModLabLogger
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.engine.sandbox.process.IsolatedLaunchSpec
import com.modlab.sandbox.engine.sandbox.process.IsolatedSlotLauncher
import dalvik.system.PathClassLoader
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal class AndroidIsolatedGuestRuntimeFactory(
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
    private val logger: ModLabLogger = AndroidModLabLogger(),
) : IsolatedGuestRuntimeFactory {
    private val envCache = ConcurrentHashMap<String, CachedIsolatedPackageEnv>()

    override fun createAndAttach(
        hostService: Service,
        spec: IsolatedLaunchSpec,
        targetIntent: Intent,
    ): AppResult<IsolatedGuestServiceInstance> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Process(
                slotIndex = spec.slotIndex,
                packageName = spec.packageName,
                code = CODE_ISO_SERVICE_CREATE_FAILED,
                message = "Failed to instantiate isolated Service ${spec.serviceClassName}: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        applyProcessNameBestEffort(spec.processName)
        val env = envCache.computeIfAbsent(spec.packageName) { buildPackageEnvironment(hostService, spec) }
        Thread.currentThread().contextClassLoader = env.classLoader
        runCatching { targetIntent.setExtrasClassLoader(env.classLoader) }

        val serviceClass = env.classLoader.loadClass(spec.serviceClassName)
        val ctor = serviceClass.getDeclaredConstructor()
        ctor.isAccessible = true
        val guestService = ctor.newInstance() as Service
        val serviceContext = IsolatedGuestContext(
            base = hostService.baseContext ?: hostService,
            spec = spec,
            guestClassLoader = env.classLoader,
            guestAppInfo = env.appInfo,
            guestResources = env.resources,
            appContextRef = env.application,
        )
        attachGuestService(guestService, hostService, serviceContext, spec.serviceClassName, env.application)
        IsolatedGuestServiceInstance(service = guestService, guestClassLoader = env.classLoader)
    }

    private fun buildPackageEnvironment(hostService: Service, spec: IsolatedLaunchSpec): CachedIsolatedPackageEnv {
        val dexPath = (listOf(spec.apkPath) + spec.splitApkPaths)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(separator = File.pathSeparator)
        val libPath = IsolatedSlotLauncher.buildIsolatedLibrarySearchPath(
            nativeLibDir = spec.nativeLibDir,
            apkPath = spec.apkPath,
            splitApkPaths = spec.splitApkPaths,
        )
        val parentLoader = hostService.classLoader?.parent ?: ClassLoader.getSystemClassLoader()
        val guestClassLoader = PathClassLoader(dexPath, libPath, parentLoader)
        val guestAppInfo = buildApplicationInfo(hostService, spec)
        val guestResources = createGuestResourcesBestEffort(hostService, spec)
        val appBaseContext = IsolatedGuestContext(
            base = hostService.baseContext ?: hostService,
            spec = spec,
            guestClassLoader = guestClassLoader,
            guestAppInfo = guestAppInfo,
            guestResources = guestResources,
        )
        val guestApp = createGuestApplicationBestEffort(spec, guestClassLoader, appBaseContext)
        appBaseContext.applicationContextOverride = guestApp
        updateActivityThreadInitialAppBestEffort(guestApp)
        return CachedIsolatedPackageEnv(guestClassLoader, guestAppInfo, guestResources, guestApp)
    }

    private fun buildApplicationInfo(hostService: Service, spec: IsolatedLaunchSpec): ApplicationInfo =
        ApplicationInfo().apply {
            packageName = spec.packageName
            processName = spec.processName
            sourceDir = spec.apkPath
            publicSourceDir = spec.apkPath
            if (spec.splitApkPaths.isNotEmpty()) {
                splitSourceDirs = spec.splitApkPaths.toTypedArray()
                splitPublicSourceDirs = spec.splitApkPaths.toTypedArray()
            }
            nativeLibraryDir = spec.nativeLibDir
            dataDir = "/data/user/0/${spec.packageName}"
            deviceProtectedDataDir = "/data/user_de/0/${spec.packageName}"
            targetSdkVersion = spec.targetSdkVersion
            minSdkVersion = spec.minSdkVersion
            flags = spec.appFlags
            theme = spec.theme
            // In Android, an isolatedProcess runs under a 99000+ isolated UID while
            // ApplicationInfo.uid retains the owning application's normal UID.
            uid = hostService.applicationInfo?.uid ?: Process.myUid()
        }

    @Suppress("DEPRECATION")
    private fun createGuestResourcesBestEffort(hostService: Service, spec: IsolatedLaunchSpec): Resources? =
        runCatching {
            val ctor = AssetManager::class.java.getDeclaredConstructor()
            ctor.isAccessible = true
            val assets = ctor.newInstance()
            val addPath = (
                reflector.findMethod(AssetManager::class.java, "addAssetPath", String::class.java) as? AppResult.Success
                )?.data ?: return@runCatching null
            reflector.invokeMethod(addPath, assets, spec.apkPath)
            spec.splitApkPaths.filter { it.isNotBlank() }.forEach { split ->
                reflector.invokeMethod(addPath, assets, split)
            }
            val hostRes = hostService.resources
            Resources(assets, hostRes.displayMetrics, hostRes.configuration)
        }.getOrNull()

    private fun createGuestApplicationBestEffort(
        spec: IsolatedLaunchSpec,
        classLoader: ClassLoader,
        baseContext: Context,
    ): Application {
        val customClass = spec.applicationClassName?.takeIf { it.isNotBlank() }
        if (customClass != null) {
            val custom = runCatching {
                val clazz = classLoader.loadClass(customClass)
                val ctor = clazz.getDeclaredConstructor()
                ctor.isAccessible = true
                val app = ctor.newInstance() as Application
                attachApplicationBase(app, baseContext)
                app.onCreate()
                app
            }.onFailure { cause ->
                logger.w(
                    TAG,
                    "Isolated guest Application failed; using lightweight fallback Application",
                    mapOf("packageName" to spec.packageName, "appClass" to customClass),
                    cause,
                )
            }.getOrNull()
            if (custom != null) return custom
        }
        return Application().also { attachApplicationBase(it, baseContext) }
    }

    private fun attachApplicationBase(application: Application, baseContext: Context) {
        val attachMethod = (
            reflector.findMethod(Application::class.java, "attach", Context::class.java) as? AppResult.Success
            )?.data
        if (attachMethod != null &&
            reflector.invokeMethod(attachMethod, application, baseContext) is AppResult.Success
        ) {
            return
        }
        val baseMethod = (
            reflector.findMethod(ContextWrapper::class.java, "attachBaseContext", Context::class.java)
                as? AppResult.Success
            )?.data
        if (baseMethod != null) {
            reflector.invokeMethod(baseMethod, application, baseContext)
        }
    }

    private fun attachGuestService(
        guestService: Service,
        hostService: Service,
        serviceContext: Context,
        className: String,
        application: Application,
    ) {
        val thread = readServiceField(hostService, "mThread")
        val token = readServiceField(hostService, "mToken") as? IBinder
        val activityManager = readServiceField(hostService, "mActivityManager")
        val attachMethod = (
            reflector.findMethodFuzzy(
                Service::class.java,
                "attach",
                listOf(
                    Context::class.java,
                    null,
                    String::class.java,
                    IBinder::class.java,
                    Application::class.java,
                    null,
                ),
            ) as? AppResult.Success
            )?.data
        val attached = attachMethod != null && reflector.invokeMethod(
            attachMethod,
            guestService,
            serviceContext,
            thread,
            className,
            token,
            application,
            activityManager,
        ) is AppResult.Success
        if (!attached) {
            val baseMethod = (
                reflector.findMethod(ContextWrapper::class.java, "attachBaseContext", Context::class.java)
                    as? AppResult.Success
                )?.data
            if (baseMethod != null) {
                reflector.invokeMethod(baseMethod, guestService, serviceContext)
            }
            setServiceField(guestService, "mApplication", application)
            setServiceField(guestService, "mClassName", className)
        }
    }

    private fun applyProcessNameBestEffort(processName: String) {
        if (processName.isBlank()) return
        runCatching {
            val setArgV0 = (
                reflector.findMethod(Process::class.java, "setArgV0", String::class.java) as? AppResult.Success
                )?.data
            if (setArgV0 != null) reflector.invokeMethod(setArgV0, null, processName)
            val sProcessName = (reflector.findField(Process::class.java, "sProcessName") as? AppResult.Success)?.data
            if (sProcessName != null) reflector.setFieldValue(sProcessName, null, processName)
            val thread = currentActivityThreadOrNull() ?: return@runCatching
            val boundField = (
                reflector.findField(thread.javaClass, "mBoundApplication") as? AppResult.Success
                )?.data ?: return@runCatching
            val boundApp = (reflector.getFieldValue(boundField, thread) as? AppResult.Success)?.data
                ?: return@runCatching
            val procField = (reflector.findField(boundApp.javaClass, "processName") as? AppResult.Success)?.data
                ?: return@runCatching
            reflector.setFieldValue(procField, boundApp, processName)
        }
    }

    private fun updateActivityThreadInitialAppBestEffort(application: Application) {
        runCatching {
            val thread = currentActivityThreadOrNull() ?: return@runCatching
            val initField = (reflector.findField(thread.javaClass, "mInitialApplication") as? AppResult.Success)?.data
                ?: return@runCatching
            reflector.setFieldValue(initField, thread, application)
        }
    }

    private fun currentActivityThreadOrNull(): Any? {
        val atClass = (reflector.findClass(ACTIVITY_THREAD_CLASS) as? AppResult.Success)?.data ?: return null
        val method = (reflector.findMethod(atClass, "currentActivityThread") as? AppResult.Success)?.data ?: return null
        return (reflector.invokeMethod(method, null) as? AppResult.Success)?.data
    }

    private fun readServiceField(service: Service, fieldName: String): Any? {
        val field = (reflector.findField(Service::class.java, fieldName) as? AppResult.Success)?.data ?: return null
        return (reflector.getFieldValue(field, service) as? AppResult.Success)?.data
    }

    private fun setServiceField(service: Service, fieldName: String, value: Any?) {
        val field = (reflector.findField(Service::class.java, fieldName) as? AppResult.Success)?.data ?: return
        reflector.setFieldValue(field, service, value)
    }

    private data class CachedIsolatedPackageEnv(
        val classLoader: ClassLoader,
        val appInfo: ApplicationInfo,
        val resources: Resources?,
        val application: Application,
    )

    private class IsolatedGuestContext(
        base: Context,
        private val spec: IsolatedLaunchSpec,
        private val guestClassLoader: ClassLoader,
        private val guestAppInfo: ApplicationInfo,
        private val guestResources: Resources?,
        appContextRef: Context? = null,
    ) : ContextWrapper(base) {
        @Volatile
        var applicationContextOverride: Context? = appContextRef

        override fun getPackageName(): String = spec.packageName

        override fun getClassLoader(): ClassLoader = guestClassLoader

        override fun getApplicationInfo(): ApplicationInfo = guestAppInfo

        override fun getPackageCodePath(): String = spec.apkPath

        override fun getPackageResourcePath(): String = spec.apkPath

        override fun getResources(): Resources = guestResources ?: super.getResources()

        override fun getAssets(): AssetManager = guestResources?.assets ?: super.getAssets()

        override fun getApplicationContext(): Context = applicationContextOverride ?: this
    }

    companion object {
        const val CODE_ISO_SERVICE_CREATE_FAILED = "ENG_PROC_ISO_SERVICE_CREATE"
        private const val TAG = "IsolatedRuntimeFactory"
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
    }
}
