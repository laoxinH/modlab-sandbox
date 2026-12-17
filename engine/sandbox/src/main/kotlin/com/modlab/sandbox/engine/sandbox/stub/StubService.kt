package com.modlab.sandbox.engine.sandbox.stub

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import com.modlab.sandbox.engine.binder.proxies.ActivityManagerProxy
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames

open class StubService : Service() {
    open val slotIndex: Int = StubActivity.UNASSIGNED_SLOT

    override fun onCreate() {
        super.onCreate()
        StubRuntimeHooks.lifecycleHook?.onStubComponentCreated(KIND_SERVICE, slotIndex, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra(ActivityManagerProxy.EXTRA_SERVICE_REQUIRE_FOREGROUND, false) == true) {
            StubServiceForegroundNotifier.promote(this, slotIndex)
        }
        return StubRuntimeHooks.serviceDispatcher?.onStartCommand(slotIndex, this, intent, flags, startId)
            ?: START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = StubRuntimeHooks.serviceDispatcher?.onBind(slotIndex, this, intent)

    override fun onRebind(intent: Intent?) {
        StubRuntimeHooks.serviceDispatcher?.onRebind(slotIndex, this, intent)
    }

    override fun onUnbind(intent: Intent?): Boolean =
        StubRuntimeHooks.serviceDispatcher?.onUnbind(slotIndex, this, intent) ?: false

    override fun onDestroy() {
        StubRuntimeHooks.serviceDispatcher?.onStubDestroyed(slotIndex, this)
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        handleTaskRemoved(rootIntent?.component?.className)
    }

    internal fun handleTaskRemoved(
        rootClassName: String?,
        onKillSelf: () -> Unit = {
            stopSelf()
            Process.killProcess(Process.myPid())
        },
    ): Boolean {
        val removedSlot = StubComponentNames.parseSlotIndexFromClassName(rootClassName)
        if (slotIndex < 0 || removedSlot == null || removedSlot != slotIndex) {
            return false
        }
        StubRuntimeHooks.lifecycleHook?.onStubTaskRemoved(slotIndex)
        onKillSelf()
        return true
    }

    class P0 : StubService() {
        override val slotIndex: Int = 0
    }

    class P1 : StubService() {
        override val slotIndex: Int = 1
    }

    class P2 : StubService() {
        override val slotIndex: Int = 2
    }

    class P3 : StubService() {
        override val slotIndex: Int = 3
    }

    class P4 : StubService() {
        override val slotIndex: Int = 4
    }

    class P5 : StubService() {
        override val slotIndex: Int = 5
    }

    class P6 : StubService() {
        override val slotIndex: Int = 6
    }

    class P7 : StubService() {
        override val slotIndex: Int = 7
    }

    class P8 : StubService() {
        override val slotIndex: Int = 8
    }

    class P9 : StubService() {
        override val slotIndex: Int = 9
    }

    class P10 : StubService() {
        override val slotIndex: Int = 10
    }

    class P11 : StubService() {
        override val slotIndex: Int = 11
    }

    class P12 : StubService() {
        override val slotIndex: Int = 12
    }

    class P13 : StubService() {
        override val slotIndex: Int = 13
    }

    class P14 : StubService() {
        override val slotIndex: Int = 14
    }

    class P15 : StubService() {
        override val slotIndex: Int = 15
    }

    companion object {
        private const val KIND_SERVICE = "service"
    }
}
