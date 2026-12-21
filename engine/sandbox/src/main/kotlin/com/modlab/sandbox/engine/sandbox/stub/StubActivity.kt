package com.modlab.sandbox.engine.sandbox.stub

import android.app.Activity
import android.app.Service
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runtime hook invoked when a pre-declared stub component (`P0`..`P15`) is created by Android AMS/PMS.
 */
fun interface StubLifecycleHook {
    fun onStubComponentCreated(componentKind: String, slotIndex: Int, component: Any)

    fun onStubActivityUnexpectedlyCreated(slotIndex: Int, activity: Activity): Boolean = false

    fun onStubTaskRemoved(slotIndex: Int) = Unit

    fun onStubActivityFinished(slotIndex: Int) = Unit

    fun onGuestFirstFrameRendered(slotIndex: Int, packageName: String, userId: Int) = Unit
}

/**
 * Runtime dispatcher forwarding `StubService$P0..P15` lifecycle calls to instantiated guest [Service]s.
 */
interface StubServiceDispatcher {
    fun onStartCommand(slotIndex: Int, hostService: Service, intent: Intent?, flags: Int, startId: Int): Int

    fun onBind(slotIndex: Int, hostService: Service, intent: Intent?): IBinder?

    fun onRebind(slotIndex: Int, hostService: Service, intent: Intent?)

    fun onUnbind(slotIndex: Int, hostService: Service, intent: Intent?): Boolean

    fun onStubDestroyed(slotIndex: Int, hostService: Service)

    fun stopVirtualService(packageName: String, className: String): Boolean
}

/**
 * Runtime dispatcher forwarding `StubJobService$P0..P15` callbacks to instantiated guest [JobService]s.
 */
interface StubJobDispatcher {
    fun onStartJob(slotIndex: Int, hostJobService: JobService, params: JobParameters?): Boolean

    fun onStopJob(slotIndex: Int, hostJobService: JobService, params: JobParameters?): Boolean
}

object StubRuntimeHooks {
    private const val DEFAULT_PROVIDER_DISPATCHER_AWAIT_TIMEOUT_MS = 5_000L

    @Volatile
    var lifecycleHook: StubLifecycleHook? = null

    @Volatile
    var serviceDispatcher: StubServiceDispatcher? = null

    @Volatile
    var jobDispatcher: StubJobDispatcher? = null

    private val providerDispatcherLock = Any()

    @Volatile
    private var providerDispatcherRef: StubContentProviderDispatcher? = null

    @Volatile
    private var providerDispatcherLatch: CountDownLatch = CountDownLatch(1)

    var providerDispatcher: StubContentProviderDispatcher?
        get() = providerDispatcherRef
        set(value) {
            synchronized(providerDispatcherLock) {
                if (value != null) {
                    providerDispatcherRef = value
                    providerDispatcherLatch.countDown()
                } else {
                    providerDispatcherLatch = CountDownLatch(1)
                    providerDispatcherRef = null
                }
            }
        }

    fun awaitProviderDispatcher(
        timeoutMs: Long = DEFAULT_PROVIDER_DISPATCHER_AWAIT_TIMEOUT_MS,
    ): StubContentProviderDispatcher? {
        providerDispatcherRef?.let { return it }
        if (timeoutMs <= 0L || isOnMainThread()) {
            return providerDispatcherRef
        }
        val latch = providerDispatcherLatch
        if (providerDispatcherRef == null) {
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return providerDispatcherRef
    }

    private fun isOnMainThread(): Boolean = runCatching {
        val mainLooper = Looper.getMainLooper()
        mainLooper != null && Looper.myLooper() === mainLooper
    }.getOrDefault(false)

    private val circuitBreakerCallbacks = ConcurrentHashMap<Int, () -> Unit>()

    fun markCircuitBreakerTripped(slotIndex: Int, onActivityFinished: () -> Unit = {}) {
        circuitBreakerCallbacks[slotIndex] = onActivityFinished
    }

    fun consumeCircuitBreakerTrip(slotIndex: Int): Boolean = circuitBreakerCallbacks.remove(slotIndex) != null

    internal fun consumeCircuitBreakerCallback(slotIndex: Int): (() -> Unit)? =
        circuitBreakerCallbacks.remove(slotIndex)

    fun clearCircuitBreakerTrips() {
        circuitBreakerCallbacks.clear()
    }
}

open class StubActivity : Activity() {
    open val slotIndex: Int = UNASSIGNED_SLOT

    /**
     * Component lane inside a process slot. Lane 0 uses the legacy `StubActivity$PN` names;
     * lanes 1..N-1 use generated `StubLaneActivityP{N}L{lane}` classes so different guest
     * activities keep distinct AMS component identities and `REORDER_TO_FRONT` can reuse them.
     */
    open val laneIndex: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val breakerCallback = StubRuntimeHooks.consumeCircuitBreakerCallback(slotIndex)
        if (breakerCallback != null) {
            finishAndRemoveTask()
            breakerCallback()
            return
        }
        if (StubRuntimeHooks.lifecycleHook?.onStubActivityUnexpectedlyCreated(slotIndex, this) == true) {
            return
        }
        StubRuntimeHooks.lifecycleHook?.onStubComponentCreated(KIND_ACTIVITY, slotIndex, this)
    }

    override fun onDestroy() {
        if (isFinishing && slotIndex >= 0) {
            StubRuntimeHooks.lifecycleHook?.onStubActivityFinished(slotIndex)
        }
        super.onDestroy()
    }

    class P0 : StubActivity() {
        override val slotIndex: Int = 0
    }

    class P1 : StubActivity() {
        override val slotIndex: Int = 1
    }

    class P2 : StubActivity() {
        override val slotIndex: Int = 2
    }

    class P3 : StubActivity() {
        override val slotIndex: Int = 3
    }

    class P4 : StubActivity() {
        override val slotIndex: Int = 4
    }

    class P5 : StubActivity() {
        override val slotIndex: Int = 5
    }

    class P6 : StubActivity() {
        override val slotIndex: Int = 6
    }

    class P7 : StubActivity() {
        override val slotIndex: Int = 7
    }

    class P8 : StubActivity() {
        override val slotIndex: Int = 8
    }

    class P9 : StubActivity() {
        override val slotIndex: Int = 9
    }

    class P10 : StubActivity() {
        override val slotIndex: Int = 10
    }

    class P11 : StubActivity() {
        override val slotIndex: Int = 11
    }

    class P12 : StubActivity() {
        override val slotIndex: Int = 12
    }

    class P13 : StubActivity() {
        override val slotIndex: Int = 13
    }

    class P14 : StubActivity() {
        override val slotIndex: Int = 14
    }

    class P15 : StubActivity() {
        override val slotIndex: Int = 15
    }

    companion object {
        const val UNASSIGNED_SLOT = -1
        private const val KIND_ACTIVITY = "activity"
    }
}
