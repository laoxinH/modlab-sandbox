package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.Context
import android.content.pm.ProviderInfo
import android.os.Bundle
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
class DefaultXposedBootstrapStep(private val xposedRuntimeEngine: XposedRuntimeEngine) : XposedBootstrapStep {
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
                val loadRequest = GuestModuleLoadRequest(
                    targetPackageName = request.packageRecord.packageName,
                    processName = request.resolvedProcessName,
                    targetAppInfo = environment.applicationInfo,
                    targetClassLoader = environment.classLoader,
                    candidates = request.moduleCandidates,
                    explicitScopes = request.explicitScopes,
                    userId = request.packageRecord.userId,
                    isFirstPackage = true,
                    appComponentFactory = environment.appComponentFactory,
                )
                xposedRuntimeEngine.loadModulesForTarget(loadRequest)
            }
        }
    }
}

/**
 * Step 6 implementation: instantiates guest [Application], attaches isolated [Context],
 * installs guest `ContentProvider`s, and invokes `Application.onCreate()`.
 */
class DefaultGuestApplicationLauncher(
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
    private val stateBinder: ActivityThreadStateBinder = ActivityThreadStateBinder(),
    private val onApplicationReady: () -> Unit = {},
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
        val application = createGuestApplication(environment)
        attachBaseContext(application, environment.guestContext)
        GuestContextIdentityPatcher.installActivityContextPatcher(
            application = application,
            hostPackageName = request.hostPackageName,
            hostUid = request.hostUid,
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
        )
        val bindResult = stateBinder.bindApplicationState(
            loadedApk = environment.loadedApk,
            application = application,
            guestContext = environment.guestContext,
        )
        if (bindResult is AppResult.Failure) {
            throw IllegalStateException(bindResult.error.message, bindResult.error.cause)
        }
        val providerCount = installGuestProviders(application, environment, request.resolvedProcessName)
        application.onCreate()
        onApplicationReady()
        GuestApplicationSession(application = application, installedProviderCount = providerCount)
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

    private fun installGuestProviders(
        application: Application,
        environment: GuestEnvironment,
        targetProcessName: String,
    ): Int {
        val providers = buildProviderInfos(environment, targetProcessName)
        return if (providers.isEmpty()) {
            0
        } else {
            invokeInstallContentProviders(application, providers)
        }
    }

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
    }
}
