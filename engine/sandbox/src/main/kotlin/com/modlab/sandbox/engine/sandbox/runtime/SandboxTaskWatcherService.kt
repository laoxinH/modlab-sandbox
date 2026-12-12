package com.modlab.sandbox.engine.sandbox.runtime

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostBridgeRegistry
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Callback invoked by [SandboxTaskWatcherService] when a guest stub task is swiped away from System Recents.
 */
fun interface RecentsTaskRemovedHandler {
    suspend fun onRecentsTaskRemoved(slotIndex: Int): AppResult<Unit>
}

/**
 * Process-wide host registry decoupling [SandboxTaskWatcherService] from Hilt so the service can
 * resolve the active host IPC bridge cleanly and remain 100% JVM unit-testable.
 */
object SandboxTaskWatcherRegistry {
    @Volatile
    var handler: RecentsTaskRemovedHandler? = null

    @Volatile
    var activeSlotCountProvider: (() -> Int)? = null

    internal suspend fun dispatchTaskRemoved(rootClassName: String?): Boolean {
        val removedSlot = StubComponentNames.parseActivitySlotIndexFromClassName(rootClassName) ?: return false
        val customHandler = handler
        val bridge = SandboxHostBridgeRegistry.activeBridge
        return when {
            customHandler != null -> {
                customHandler.onRecentsTaskRemoved(removedSlot)
                true
            }

            bridge != null -> {
                bridge.handleRecentsTaskRemoved(removedSlot)
                true
            }

            else -> false
        }
    }

    internal fun currentActiveSlotCount(): Int {
        val provider = activeSlotCountProvider
        return provider?.invoke() ?: SandboxHostBridgeRegistry.activeBridge?.activeSlotCount ?: 0
    }

    internal fun resetForTest() {
        handler = null
        activeSlotCountProvider = null
    }
}

/**
 * Starts and stops [SandboxTaskWatcherService] in the host process based on active guest slot count,
 * ensuring zero background service runs when no guest app is active.
 */
object SandboxTaskWatcherController {
    private val serviceRunning = AtomicBoolean(false)

    fun syncWithActiveSlots(context: Context, activeSlotCount: Int, logger: ModLabLogger = NoOpModLabLogger) {
        if (activeSlotCount > 0) {
            ensureStarted(context, logger)
        } else {
            ensureStopped(context, logger)
        }
    }

    fun ensureStarted(context: Context, logger: ModLabLogger = NoOpModLabLogger): Boolean {
        if (serviceRunning.get()) return true
        val startResult = runCatching {
            context.startService(Intent(context, SandboxTaskWatcherService::class.java)) != null
        }
        val started = startResult.getOrElse { cause ->
            logger.w(
                TAG,
                "Unable to start SandboxTaskWatcherService in current process state",
                mapOf("reason" to cause.javaClass.simpleName),
                cause,
            )
            false
        }
        if (started) {
            serviceRunning.set(true)
        }
        return started
    }

    fun ensureStopped(context: Context, logger: ModLabLogger = NoOpModLabLogger) {
        if (!serviceRunning.getAndSet(false)) return
        runCatching {
            context.stopService(Intent(context, SandboxTaskWatcherService::class.java))
        }.onFailure { cause ->
            logger.w(TAG, "Failed to stop SandboxTaskWatcherService", emptyMap(), cause)
        }
    }

    internal fun markServiceRunning(running: Boolean) {
        serviceRunning.set(running)
    }

    private const val TAG = "TaskWatcherCtrl"
}

/**
 * Lightweight host-process Service (`android:stopWithTask="false"`) that receives [onTaskRemoved]
 * whenever any task owned by the sandbox package is swiped away from System Recents.
 *
 * Because this service lives in the host main process rather than `:p0`..`:p15`, it reliably
 * intercepts Recents swipes even when Android 17's cgroup freezer has frozen the swiped guest slot
 * process or when the guest app has no running `StubService$P<N>`.
 */
class SandboxTaskWatcherService : Service() {
    override fun onCreate() {
        super.onCreate()
        SandboxTaskWatcherController.markServiceRunning(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        SandboxTaskWatcherController.markServiceRunning(true)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        handleTaskRemoved(rootIntent?.component?.className) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        SandboxTaskWatcherController.markServiceRunning(false)
        super.onDestroy()
    }

    internal fun handleTaskRemoved(rootClassName: String?, onIdleStop: () -> Unit = { stopSelf() }): Boolean {
        val handled = runBlocking { SandboxTaskWatcherRegistry.dispatchTaskRemoved(rootClassName) }
        if (handled && SandboxTaskWatcherRegistry.currentActiveSlotCount() == 0) {
            SandboxTaskWatcherController.markServiceRunning(false)
            onIdleStop()
        }
        return handled
    }
}
