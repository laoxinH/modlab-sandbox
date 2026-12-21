package com.modlab.sandbox.engine.sandbox.stub

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.engine.sandbox.runtime.IsolatedGuestServiceHost

/**
 * Genuine `android:isolatedProcess="true"` host Service stubs (`:iso0`..`:iso3`).
 *
 * Runs directly in Android's kernel-enforced `u:r:isolated_app` SELinux domain and `99000+` UID.
 * Never touches host private data directories, `SandboxIpcProvider`, Native IO hooks, or LSPlant.
 */
open class StubIsolatedService : Service() {
    open val isolatedSlotIndex: Int = UNASSIGNED_ISOLATED_SLOT

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        IsolatedGuestServiceHost.shared.onStartCommand(isolatedSlotIndex, this, intent, flags, startId)

    override fun onBind(intent: Intent?): IBinder? =
        IsolatedGuestServiceHost.shared.onBind(isolatedSlotIndex, this, intent)

    override fun onRebind(intent: Intent?) {
        IsolatedGuestServiceHost.shared.onRebind(isolatedSlotIndex, this, intent)
    }

    override fun onUnbind(intent: Intent?): Boolean =
        IsolatedGuestServiceHost.shared.onUnbind(isolatedSlotIndex, this, intent)

    override fun onDestroy() {
        IsolatedGuestServiceHost.shared.onStubDestroyed(isolatedSlotIndex, this)
        super.onDestroy()
    }

    class I0 : StubIsolatedService() {
        override val isolatedSlotIndex: Int = 0
    }

    class I1 : StubIsolatedService() {
        override val isolatedSlotIndex: Int = 1
    }

    class I2 : StubIsolatedService() {
        override val isolatedSlotIndex: Int = 2
    }

    class I3 : StubIsolatedService() {
        override val isolatedSlotIndex: Int = 3
    }

    companion object {
        const val UNASSIGNED_ISOLATED_SLOT = -1
    }
}
