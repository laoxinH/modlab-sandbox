package com.modlab.sandbox.launch

import android.content.Intent
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.shortcut.SandboxShortcutPinHelper
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GuestLaunchSplashRequestTest {
    @Test
    fun `parseLaunchRequest parses valid Intent extras and normalizes fields`() {
        val intent: Intent = mockk()
        every { intent.getStringExtra(SandboxShortcutPinHelper.EXTRA_PACKAGE_NAME) } returns " tv.danmaku.bili "
        every {
            intent.getIntExtra(SandboxShortcutPinHelper.EXTRA_USER_ID, VirtualApp.DEFAULT_USER_ID)
        } returns 2
        every { intent.getStringExtra(SandboxShortcutPinHelper.EXTRA_APP_LABEL) } returns " Bilibili "
        every { intent.getStringExtra(SandboxShortcutPinHelper.EXTRA_DISPLAY_ALIAS) } returns " 二号 "
        every { intent.getStringExtra(SandboxShortcutPinHelper.EXTRA_ICON_PATH) } returns " /data/icon.png "

        val request = GuestLaunchSplashActivity.parseLaunchRequest(intent)
        assertNotNull(request)
        requireNotNull(request)
        assertEquals("tv.danmaku.bili", request.packageName)
        assertEquals(2, request.userId)
        assertEquals("二号", request.displayName)
        assertEquals("分身 2", request.cloneBadgeLabel)
        assertEquals("/data/icon.png", request.iconPath)
        assertEquals("二", request.monogramInitial)
    }

    @Test
    fun `parseLaunchRequest rejects null intent blank packageName and negative userId`() {
        assertNull(GuestLaunchSplashActivity.parseLaunchRequest(intent = null))
        assertNull(GuestLaunchSplashActivity.parseLaunchRequest(packageName = null, userId = 0))
        assertNull(GuestLaunchSplashActivity.parseLaunchRequest(packageName = "   ", userId = 0))
        assertNull(GuestLaunchSplashActivity.parseLaunchRequest(packageName = "com.example.app", userId = -1))
    }

    @Test
    fun `GuestLaunchRequest resolves fallback displayName and cloneBadgeLabel cleanly`() {
        val primary = requireNotNull(
            GuestLaunchSplashActivity.parseLaunchRequest(
                packageName = "com.example.demo",
                userId = VirtualApp.DEFAULT_USER_ID,
                appLabel = "   ",
                displayAlias = " ",
                iconPath = "",
            ),
        )
        assertEquals("com.example.demo", primary.displayName)
        assertNull(primary.cloneBadgeLabel)
        assertNull(primary.iconPath)
        assertEquals("C", primary.monogramInitial)

        val cloneWithoutAlias = requireNotNull(
            GuestLaunchSplashActivity.parseLaunchRequest(
                packageName = "com.example.demo",
                userId = 1,
                appLabel = "Demo",
                displayAlias = null,
            ),
        )
        assertEquals("Demo", cloneWithoutAlias.displayName)
        assertEquals("分身 1", cloneWithoutAlias.cloneBadgeLabel)
    }

    @Test
    fun `stageToMessage maps all LaunchStage values to expected Chinese labels`() {
        assertEquals(
            GuestLaunchSplashActivity.PHASE_PREPARING,
            GuestLaunchSplashActivity.stageToMessage(LaunchStage.PREPARING_ENVIRONMENT),
        )
        assertEquals(
            GuestLaunchSplashActivity.PHASE_PREWARMING,
            GuestLaunchSplashActivity.stageToMessage(LaunchStage.PREWARMING_PROCESS),
        )
        assertEquals(
            GuestLaunchSplashActivity.PHASE_MOUNTING_IO,
            GuestLaunchSplashActivity.stageToMessage(LaunchStage.MOUNTING_SANDBOX_IO),
        )
        assertEquals(
            GuestLaunchSplashActivity.PHASE_LOADING_XPOSED,
            GuestLaunchSplashActivity.stageToMessage(LaunchStage.LOADING_XPOSED_MODULES),
        )
        assertEquals(
            GuestLaunchSplashActivity.PHASE_INITIALIZING_APP,
            GuestLaunchSplashActivity.stageToMessage(LaunchStage.INITIALIZING_APPLICATION),
        )
        assertEquals(
            GuestLaunchSplashActivity.PHASE_STARTING,
            GuestLaunchSplashActivity.stageToMessage(LaunchStage.STARTING_ACTIVITY),
        )
        assertEquals(
            GuestLaunchSplashActivity.PHASE_FIRST_FRAME,
            GuestLaunchSplashActivity.stageToMessage(LaunchStage.FIRST_FRAME_RENDERED),
        )
    }
}
