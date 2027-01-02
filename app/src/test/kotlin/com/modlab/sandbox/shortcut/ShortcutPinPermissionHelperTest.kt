package com.modlab.sandbox.shortcut

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ShortcutPinPermissionHelperTest {
    @Test
    fun `mapAppOpMode classifies explicit allow, deny, and unknown values safely`() {
        assertEquals(ShortcutPinPermissionStatus.ALLOWED, ShortcutPinPermissionHelper.mapAppOpMode(0))
        assertEquals(ShortcutPinPermissionStatus.DENIED, ShortcutPinPermissionHelper.mapAppOpMode(1))
        assertEquals(ShortcutPinPermissionStatus.DENIED, ShortcutPinPermissionHelper.mapAppOpMode(2))
        assertEquals(ShortcutPinPermissionStatus.UNKNOWN, ShortcutPinPermissionHelper.mapAppOpMode(3))
        assertEquals(ShortcutPinPermissionStatus.UNKNOWN, ShortcutPinPermissionHelper.mapAppOpMode(5))
        assertEquals(ShortcutPinPermissionStatus.UNKNOWN, ShortcutPinPermissionHelper.mapAppOpMode(null))
    }

    @Test
    fun `evaluatePinAction handles invalid, existing, and unsupported cases`() {
        assertEquals(
            ShortcutPinDecision.INVALID_TARGET,
            SandboxShortcutPinHelper.evaluatePinAction("", 0, false, true, ShortcutPinPermissionStatus.ALLOWED),
        )
        assertEquals(
            ShortcutPinDecision.UPDATE_EXISTING,
            SandboxShortcutPinHelper.evaluatePinAction(
                packageName = "com.example.app",
                userId = 0,
                alreadyPinned = true,
                pinSupported = true,
                permissionStatus = ShortcutPinPermissionStatus.DENIED,
            ),
        )
        assertEquals(
            ShortcutPinDecision.UNSUPPORTED_LAUNCHER,
            SandboxShortcutPinHelper.evaluatePinAction(
                packageName = "com.example.app",
                userId = 0,
                alreadyPinned = false,
                pinSupported = false,
                permissionStatus = ShortcutPinPermissionStatus.ALLOWED,
            ),
        )
    }

    @Test
    fun `evaluatePinAction distinguishes denied permission from normal request`() {
        assertEquals(
            ShortcutPinDecision.PERMISSION_DENIED,
            SandboxShortcutPinHelper.evaluatePinAction(
                packageName = "com.example.app",
                userId = 0,
                alreadyPinned = false,
                pinSupported = true,
                permissionStatus = ShortcutPinPermissionStatus.DENIED,
            ),
        )
        assertEquals(
            ShortcutPinDecision.REQUEST_PIN,
            SandboxShortcutPinHelper.evaluatePinAction(
                packageName = "com.example.app",
                userId = 0,
                alreadyPinned = false,
                pinSupported = true,
                permissionStatus = ShortcutPinPermissionStatus.UNKNOWN,
            ),
        )
    }
}
