package com.modlab.sandbox.engine.sandbox.runtime

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.common.logging.AndroidModLabLogger
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.process.AndroidIsolatedIntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.IsolatedIntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.IsolatedLaunchSpec
import com.modlab.sandbox.engine.sandbox.process.IsolatedSlotLauncher
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class IsolatedGuestServiceInstance(val service: Service, val guestClassLoader: ClassLoader)

/**
 * Factory creating a guest [Service] inside a genuine `u:r:isolated_app` process; abstracted
 * so [IsolatedGuestServiceHost] lifecycle forwarding is 100% JVM-testable.
 */
fun interface IsolatedGuestRuntimeFactory {
    fun createAndAttach(
        hostService: Service,
        spec: IsolatedLaunchSpec,
        targetIntent: Intent,
    ): AppResult<IsolatedGuestServiceInstance>
}

/**
 * Lightweight, zero-IPC, zero-disk-write runtime hosted inside `StubIsolatedService$I0..I3`.
 *
 * Unwraps compact launch metadata from flat `Intent` extras, instantiates the guest [Service]
 * via [IsolatedGuestRuntimeFactory], caches active instances by `(packageName, className)`, and
 * forwards standard [Service] lifecycle callbacks.
 */
class IsolatedGuestServiceHost(
    private val runtimeFactory: IsolatedGuestRuntimeFactory = AndroidIsolatedGuestRuntimeFactory(),
    private val carrier: IsolatedIntentCarrierBridge = AndroidIsolatedIntentCarrierBridge,
    private val logger: ModLabLogger = AndroidModLabLogger(),
) {
    private val activeServices = ConcurrentHashMap<ServiceKey, ActiveIsolatedService>()

    fun onStartCommand(slotIndex: Int, hostService: Service, intent: Intent?, flags: Int, startId: Int): Int {
        val resolved = resolveOrCreate(slotIndex, hostService, intent) ?: return Service.START_NOT_STICKY
        resolved.record.started.set(true)
        return runCatching {
            resolved.record.service.onStartCommand(resolved.targetIntent, flags, startId)
        }.onFailure { cause ->
            logger.e(
                TAG,
                "Isolated guest Service onStartCommand failed",
                mapOf("service" to resolved.key.className),
                cause,
            )
        }.getOrDefault(Service.START_NOT_STICKY)
    }

    fun onBind(slotIndex: Int, hostService: Service, intent: Intent?): IBinder? {
        val resolved = resolveOrCreate(slotIndex, hostService, intent) ?: return null
        resolved.record.bindCount.incrementAndGet()
        return runCatching {
            resolved.record.service.onBind(resolved.targetIntent)
        }.onFailure { cause ->
            resolved.record.bindCount.decrementAndGet()
            logger.e(TAG, "Isolated guest Service onBind failed", mapOf("service" to resolved.key.className), cause)
        }.getOrNull()
    }

    fun onRebind(slotIndex: Int, hostService: Service, intent: Intent?) {
        val resolved = lookupActive(intent) ?: return
        resolved.record.bindCount.incrementAndGet()
        runCatching {
            resolved.record.service.onRebind(resolved.targetIntent)
        }.onFailure { cause ->
            logger.w(TAG, "Isolated guest Service onRebind failed", mapOf("service" to resolved.key.className), cause)
        }
    }

    fun onUnbind(slotIndex: Int, hostService: Service, intent: Intent?): Boolean {
        val resolved = lookupActive(intent) ?: return false
        val remaining = resolved.record.bindCount.decrementAndGet().coerceAtLeast(0)
        val allowRebind = runCatching {
            resolved.record.service.onUnbind(resolved.targetIntent)
        }.onFailure { cause ->
            logger.w(TAG, "Isolated guest Service onUnbind failed", mapOf("service" to resolved.key.className), cause)
        }.getOrDefault(false)
        if (remaining == 0 && !resolved.record.started.get()) {
            destroyAndRemove(resolved.key, resolved.record)
        }
        return allowRebind
    }

    fun onStubDestroyed(slotIndex: Int, hostService: Service) {
        val entries = activeServices.entries.toList()
        for ((key, record) in entries) {
            destroyAndRemove(key, record)
        }
    }

    fun activeServiceCount(): Int = activeServices.size

    fun isServiceActive(packageName: String, className: String): Boolean =
        activeServices.containsKey(ServiceKey(packageName, className))

    private fun resolveOrCreate(slotIndex: Int, hostService: Service, stubIntent: Intent?): ResolvedIsolatedService? {
        val unwrapped = stubIntent?.let { IsolatedSlotLauncher.unwrapServiceIntent(it, carrier) } ?: return null
        val spec = unwrapped.spec
        val key = ServiceKey(spec.packageName, spec.serviceClassName)
        val record = activeServices[key]
            ?: createAndRegister(slotIndex, key, hostService, spec, unwrapped.targetIntent)
        return record?.let {
            runCatching { unwrapped.targetIntent.setExtrasClassLoader(it.guestClassLoader) }
            ResolvedIsolatedService(key, it, unwrapped.targetIntent)
        }
    }

    private fun createAndRegister(
        slotIndex: Int,
        key: ServiceKey,
        hostService: Service,
        spec: IsolatedLaunchSpec,
        targetIntent: Intent,
    ): ActiveIsolatedService? {
        val instance = when (val created = runtimeFactory.createAndAttach(hostService, spec, targetIntent)) {
            is AppResult.Failure -> {
                logger.e(
                    TAG,
                    "Failed to instantiate isolated guest Service",
                    mapOf("isoSlot" to slotIndex.toString(), "service" to key.className, "code" to created.error.code),
                    created.error.cause,
                )
                return null
            }

            is AppResult.Success -> created.data
        }
        val candidate = ActiveIsolatedService(instance.service, instance.guestClassLoader)
        val existing = activeServices.putIfAbsent(key, candidate)
        if (existing != null) return existing
        val createdOk = runCatching { instance.service.onCreate() }.onFailure { cause ->
            activeServices.remove(key, candidate)
            logger.e(TAG, "Isolated guest Service onCreate threw", mapOf("service" to key.className), cause)
        }.isSuccess
        return if (createdOk) candidate else null
    }

    private fun lookupActive(stubIntent: Intent?): ResolvedIsolatedService? {
        val unwrapped = stubIntent?.let { IsolatedSlotLauncher.unwrapServiceIntent(it, carrier) } ?: return null
        val key = ServiceKey(unwrapped.spec.packageName, unwrapped.spec.serviceClassName)
        return activeServices[key]?.let { record ->
            runCatching { unwrapped.targetIntent.setExtrasClassLoader(record.guestClassLoader) }
            ResolvedIsolatedService(key, record, unwrapped.targetIntent)
        }
    }

    private fun destroyAndRemove(key: ServiceKey, record: ActiveIsolatedService) {
        if (!activeServices.remove(key, record)) return
        runCatching { record.service.onDestroy() }.onFailure { cause ->
            logger.w(TAG, "Isolated guest Service onDestroy threw", mapOf("service" to key.className), cause)
        }
    }

    private data class ServiceKey(val packageName: String, val className: String)

    private class ActiveIsolatedService(
        val service: Service,
        val guestClassLoader: ClassLoader,
        val started: AtomicBoolean = AtomicBoolean(false),
        val bindCount: AtomicInteger = AtomicInteger(0),
    )

    private data class ResolvedIsolatedService(
        val key: ServiceKey,
        val record: ActiveIsolatedService,
        val targetIntent: Intent,
    )

    companion object {
        private const val TAG = "IsolatedGuestServiceHost"
        val shared: IsolatedGuestServiceHost by lazy { IsolatedGuestServiceHost() }
    }
}
