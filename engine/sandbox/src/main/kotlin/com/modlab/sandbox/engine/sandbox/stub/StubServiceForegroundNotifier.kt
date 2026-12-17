package com.modlab.sandbox.engine.sandbox.stub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log

/**
 * Bridges the guest's `Context.startForegroundService()` contract to the host stub Service.
 *
 * Android gives a host process five seconds to call `Service.startForeground()` after an FGS
 * start. Guest SDKs sometimes perform slow bootstrap work before their own service reaches
 * `startForeground`, which would otherwise produce a foreground-service ANR even though the
 * virtual service is healthy. Promote the host stub immediately with a neutral notification.
 * The guest can replace it later by calling its own `startForeground()`.
 */
internal object StubServiceForegroundNotifier {
    private const val TAG = "ModLabStubFgs"
    private const val CHANNEL_ID = "modlab_sandbox_guest_services"
    private const val CHANNEL_NAME = "ModLab 后台服务"
    private const val NOTIFICATION_ID_BASE = 0x4D4C0000

    fun promote(hostService: Service, slotIndex: Int) {
        runCatching {
            ensureChannel(hostService)
            val notification = buildNotification(hostService)
            val notificationId = NOTIFICATION_ID_BASE + slotIndex.coerceAtLeast(0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                hostService.startForeground(
                    notificationId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                hostService.startForeground(notificationId, notification)
            }
        }.onFailure { cause ->
            Log.w(TAG, "Failed to promote stub service slot=$slotIndex", cause)
        }
    }

    private fun ensureChannel(hostService: Service) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = hostService.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW).apply {
            description = "Virtual guest services"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(channel)
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(hostService: Service): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(hostService, CHANNEL_ID)
        } else {
            Notification.Builder(hostService)
        }
        return builder
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("ModLab 沙盒")
            .setContentText("虚拟应用后台服务运行中")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(Notification.PRIORITY_LOW)
            .build()
    }
}
