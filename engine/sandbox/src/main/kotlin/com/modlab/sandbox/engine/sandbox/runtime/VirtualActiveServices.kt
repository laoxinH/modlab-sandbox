package com.modlab.sandbox.engine.sandbox.runtime

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.engine.sandbox.bootstrap.AndroidGuestFrameworkBridge
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapReport
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestEnvironment
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestFrameworkBridge
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.stub.StubServiceDispatcher
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Abstraction for instantiating and attaching a guest [Service] inside a `:p0`..`:p15` process.
 */
interface GuestServiceFactory {
    fun createAndAttach(
        hostService: Service,
        report: GuestBootstrapReport,
        targetClassName: String,
        targetIntent: Intent,
    ): AppResult<Service>
}

class AndroidGuestServiceFactory(
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
    private val frameworkBridge: GuestFrameworkBridge = AndroidGuestFrameworkBridge(reflector),
) : GuestServiceFactory {
    override fun createAndAttach(
        hostService: Service,
        report: GuestBootstrapReport,
        targetClassName: String,
        targetIntent: Intent,
    ): AppResult<Service> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Process(
                slotIndex = report.slotIndex,
                packageName = report.packageName,
                code = CODE_SERVICE_CREATE_FAILED,
                message = "Failed to instantiate guest Service $targetClassName: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val env = report.environment
        val guestService = instantiateService(env, targetClassName, targetIntent)
        val serviceContext = createServiceContext(env, hostService)
        attachGuestService(
            guestService = guestService,
            hostService = hostService,
            serviceContext = serviceContext,
            className = targetClassName,
            application = report.applicationSession.application,
        )
        guestService
    }

    private fun instantiateService(env: GuestEnvironment, className: String, targetIntent: Intent): Service {
        val factory = env.appComponentFactory
        if (factory != null) {
            return factory.instantiateService(env.classLoader, className, targetIntent)
        }
        val serviceClass = env.classLoader.loadClass(className)
        val ctor = serviceClass.getDeclaredConstructor()
        ctor.isAccessible = true
        return ctor.newInstance() as Service
    }

    private fun createServiceContext(env: GuestEnvironment, hostService: Service): Context {
        val ctx = (frameworkBridge.createIsolatedContext(env.loadedApk, hostService) as? AppResult.Success)?.data
            ?: env.guestContext
        com.modlab.sandbox.engine.sandbox.bootstrap.GuestContextIdentityPatcher.patchContext(
            context = ctx,
            hostPackageName = hostService.packageName,
            hostUid = env.applicationInfo.uid,
            reflector = reflector,
        )
        return ctx
    }

    private fun attachGuestService(
        guestService: Service,
        hostService: Service,
        serviceContext: Context,
        className: String,
        application: Application?,
    ) {
        val thread = readHostServiceField(hostService, "mThread")
        val token = readHostServiceField(hostService, "mToken") as? IBinder
        val activityManager = readHostServiceField(hostService, "mActivityManager")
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
            attachFallback(guestService, serviceContext, application, className)
        }
    }

    private fun attachFallback(
        guestService: Service,
        serviceContext: Context,
        application: Application?,
        className: String,
    ) {
        val baseMethod = (
            reflector.findMethod(android.content.ContextWrapper::class.java, "attachBaseContext", Context::class.java)
                as? AppResult.Success
            )?.data
        if (baseMethod != null) {
            reflector.invokeMethod(baseMethod, guestService, serviceContext)
        }
        setServiceField(guestService, "mApplication", application)
        setServiceField(guestService, "mClassName", className)
    }

    private fun readHostServiceField(hostService: Service, fieldName: String): Any? {
        val field = (reflector.findField(Service::class.java, fieldName) as? AppResult.Success)?.data ?: return null
        return (reflector.getFieldValue(field, hostService) as? AppResult.Success)?.data
    }

    private fun setServiceField(target: Service, fieldName: String, value: Any?) {
        val field = (reflector.findField(Service::class.java, fieldName) as? AppResult.Success)?.data ?: return
        reflector.setFieldValue(field, target, value)
    }

    companion object {
        const val CODE_SERVICE_CREATE_FAILED = "ENG_PROC_SERVICE_CREATE"
    }
}

/**
 * In-process virtual `ActiveServices` dispatcher hosted inside `:p0`..`:p15`.
 *
 * Unwraps `StubService$PN` intents, instantiates and caches real guest [Service] instances under
 * the guest `ClassLoader`, dispatches `onCreate` / `onStartCommand` / `onBind` / `onUnbind`,
 * and returns the guest's real [IBinder] to Android AMS so `bindService()` succeeds immediately.
 */
class VirtualActiveServices(
    private val intentRewriter: StubIntentRewriter,
    private val ensureBootstrapped: (
        slotIndex: Int,
        packageName: String,
        userId: Int,
    ) -> AppResult<GuestBootstrapReport>,
    private val serviceFactory: GuestServiceFactory = AndroidGuestServiceFactory(),
    private val logger: ModLabLogger = NoOpModLabLogger,
) : StubServiceDispatcher {
    private val activeServices = ConcurrentHashMap<ServiceKey, ActiveGuestService>()

    override fun onStartCommand(slotIndex: Int, hostService: Service, intent: Intent?, flags: Int, startId: Int): Int {
        val resolved = resolveOrCreateGuestService(slotIndex, hostService, intent) ?: return Service.START_NOT_STICKY
        resolved.record.started.set(true)
        runCatching {
            resolved.record.service.onStartCommand(resolved.targetIntent, flags, startId)
        }.onFailure { cause ->
            logger.e(TAG, "Guest Service onStartCommand failed", mapOf("service" to resolved.key.className), cause)
        }
        // Always return START_NOT_STICKY to AMS for pooled StubService$PN slots: returning START_STICKY
        // causes Android to auto-resurrect killed/stopped/reassigned slots as orphan processes that hold
        // guest WebView/SQLite locks and crash subsequent launches (crbug.com/558377).
        return Service.START_NOT_STICKY
    }

    override fun onBind(slotIndex: Int, hostService: Service, intent: Intent?): IBinder? {
        val resolved = resolveOrCreateGuestService(slotIndex, hostService, intent) ?: return null
        resolved.record.bindCount.incrementAndGet()
        return runCatching {
            resolved.record.service.onBind(resolved.targetIntent)
        }.onFailure { cause ->
            resolved.record.bindCount.decrementAndGet()
            logger.e(TAG, "Guest Service onBind failed", mapOf("service" to resolved.key.className), cause)
        }.getOrNull()
    }

    override fun onRebind(slotIndex: Int, hostService: Service, intent: Intent?) {
        val resolved = lookupActiveGuestService(intent) ?: return
        resolved.record.bindCount.incrementAndGet()
        runCatching {
            resolved.record.service.onRebind(resolved.targetIntent)
        }.onFailure { cause ->
            logger.w(TAG, "Guest Service onRebind failed", mapOf("service" to resolved.key.className), cause)
        }
    }

    override fun onUnbind(slotIndex: Int, hostService: Service, intent: Intent?): Boolean {
        val resolved = lookupActiveGuestService(intent) ?: return false
        val remainingBinds = resolved.record.bindCount.decrementAndGet().coerceAtLeast(0)
        val allowRebind = runCatching {
            resolved.record.service.onUnbind(resolved.targetIntent)
        }.onFailure { cause ->
            logger.w(TAG, "Guest Service onUnbind failed", mapOf("service" to resolved.key.className), cause)
        }.getOrDefault(false)
        if (remainingBinds == 0 && !resolved.record.started.get()) {
            destroyAndRemove(resolved.key, resolved.record)
        }
        return allowRebind
    }

    override fun onStubDestroyed(slotIndex: Int, hostService: Service) {
        val snapshot = activeServices.entries.toList()
        for ((key, record) in snapshot) {
            destroyAndRemove(key, record)
        }
    }

    override fun stopVirtualService(packageName: String, className: String): Boolean {
        val key = ServiceKey(packageName, className)
        val record = activeServices[key] ?: return false
        record.started.set(false)
        if (record.bindCount.get() <= 0) {
            destroyAndRemove(key, record)
        }
        return true
    }

    fun activeServiceCount(): Int = activeServices.size

    fun isServiceActive(packageName: String, className: String): Boolean =
        activeServices.containsKey(ServiceKey(packageName, className))

    private fun resolveOrCreateGuestService(
        slotIndex: Int,
        hostService: Service,
        stubIntent: Intent?,
    ): ResolvedGuestService? {
        val unwrapped = stubIntent?.let { (intentRewriter.unwrapStubIntent(it) as? AppResult.Success)?.data }
        val env = unwrapped?.envelope ?: return null
        val resolvedSlot = if (env.slotIndex >= 0) env.slotIndex else slotIndex
        val report = (ensureBootstrapped(resolvedSlot, env.targetPackageName, env.userId) as? AppResult.Success)?.data
            ?: return null
        runCatching { unwrapped.targetIntent.setExtrasClassLoader(report.environment.classLoader) }
        val key = ServiceKey(env.targetPackageName, env.targetClassName)
        val record = activeServices[key]
            ?: createAndRegisterService(key, hostService, report, unwrapped.targetIntent)
        return record?.let { ResolvedGuestService(key, it, unwrapped.targetIntent) }
    }

    private fun createAndRegisterService(
        key: ServiceKey,
        hostService: Service,
        report: GuestBootstrapReport,
        targetIntent: Intent,
    ): ActiveGuestService? {
        val created = when (
            val res = serviceFactory.createAndAttach(
                hostService,
                report,
                key.className,
                targetIntent,
            )
        ) {
            is AppResult.Failure -> {
                logger.e(
                    TAG,
                    "Failed to create guest Service",
                    mapOf("service" to key.className, "code" to res.error.code),
                    res.error.cause,
                )
                return null
            }

            is AppResult.Success -> res.data
        }
        val candidate = ActiveGuestService(service = created, guestClassLoader = report.environment.classLoader)
        val existing = activeServices.putIfAbsent(key, candidate)
        if (existing != null) return existing
        val createdOk = runCatching { created.onCreate() }.onFailure { cause ->
            activeServices.remove(key, candidate)
            logger.e(TAG, "Guest Service onCreate threw", mapOf("service" to key.className), cause)
        }.isSuccess
        return if (createdOk) candidate else null
    }

    private fun lookupActiveGuestService(stubIntent: Intent?): ResolvedGuestService? {
        val unwrapped = stubIntent?.let { (intentRewriter.unwrapStubIntent(it) as? AppResult.Success)?.data }
            ?: return null
        val key = ServiceKey(unwrapped.envelope.targetPackageName, unwrapped.envelope.targetClassName)
        return activeServices[key]?.let { record ->
            runCatching { unwrapped.targetIntent.setExtrasClassLoader(record.guestClassLoader) }
            ResolvedGuestService(key, record, unwrapped.targetIntent)
        }
    }

    private fun destroyAndRemove(key: ServiceKey, record: ActiveGuestService) {
        if (!activeServices.remove(key, record)) return
        runCatching { record.service.onDestroy() }.onFailure { cause ->
            logger.w(TAG, "Guest Service onDestroy threw", mapOf("service" to key.className), cause)
        }
    }

    private data class ServiceKey(val packageName: String, val className: String)

    private class ActiveGuestService(
        val service: Service,
        val guestClassLoader: ClassLoader,
        val started: AtomicBoolean = AtomicBoolean(false),
        val bindCount: AtomicInteger = AtomicInteger(0),
    )

    private data class ResolvedGuestService(
        val key: ServiceKey,
        val record: ActiveGuestService,
        val targetIntent: Intent,
    )

    companion object {
        private const val TAG = "VirtualActiveServices"
    }
}
