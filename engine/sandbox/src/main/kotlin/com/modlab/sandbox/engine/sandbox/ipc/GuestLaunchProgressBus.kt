package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.engine.api.LaunchStage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class GuestLaunchProgressEvent(
    val packageName: String,
    val userId: Int,
    val slotIndex: Int,
    val stage: LaunchStage,
)

/**
 * Host-process in-memory event bus streaming real fine-grained [LaunchStage] transitions
 * reported by `:p0`..`:p15` guest slots to `GuestLaunchSplashActivity`.
 */
@Singleton
class GuestLaunchProgressBus @Inject constructor() {
    private val events = MutableSharedFlow<GuestLaunchProgressEvent>(extraBufferCapacity = BUFFER_CAPACITY)

    fun publish(event: GuestLaunchProgressEvent) {
        events.tryEmit(event)
    }

    fun observe(packageName: String, userId: Int): Flow<LaunchStage> = events
        .filter { it.packageName == packageName && it.userId == userId }
        .map { it.stage }

    companion object {
        private const val BUFFER_CAPACITY = 32
    }
}
