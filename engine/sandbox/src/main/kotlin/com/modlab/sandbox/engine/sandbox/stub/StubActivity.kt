package com.modlab.sandbox.engine.sandbox.stub

import android.app.Activity
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import java.util.concurrent.ConcurrentHashMap

/**
 * Runtime hook invoked when a pre-declared stub component (`P0`..`P15`) is created by Android AMS/PMS.
 */
fun interface StubLifecycleHook {
    fun onStubComponentCreated(componentKind: String, slotIndex: Int, component: Any)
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

object StubRuntimeHooks {
    @Volatile
    var lifecycleHook: StubLifecycleHook? = null

    @Volatile
    var serviceDispatcher: StubServiceDispatcher? = null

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val breakerCallback = StubRuntimeHooks.consumeCircuitBreakerCallback(slotIndex)
        if (breakerCallback != null) {
            finishAndRemoveTask()
            breakerCallback()
            return
        }
        StubRuntimeHooks.lifecycleHook?.onStubComponentCreated(KIND_ACTIVITY, slotIndex, this)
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
