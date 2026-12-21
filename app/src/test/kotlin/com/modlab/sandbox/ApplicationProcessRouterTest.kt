package com.modlab.sandbox

import com.modlab.sandbox.engine.sandbox.ipc.ProcessRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ApplicationProcessRouterTest {
    @Test
    fun `host main process skips early HiddenAPI call in attachBaseContext and routes to onHostMain`() {
        var hiddenApiCalled = false
        var hostCreated = false
        var guestSlot: Int? = null

        val role = ApplicationProcessRouter.onAttachBaseContext(
            processName = "com.modlab.sandbox",
            hostPackageName = "com.modlab.sandbox",
            exemptHiddenApis = { hiddenApiCalled = true },
        )
        ApplicationProcessRouter.onCreate(
            role = role,
            onHostMain = { hostCreated = true },
            onGuestSlot = { guestSlot = it },
        )

        assertEquals(ProcessRole.HostMain, role)
        assertFalse(hiddenApiCalled)
        assertTrue(hostCreated)
        assertEquals(null, guestSlot)
    }

    @Test
    fun `guest slot process calls HiddenAPI exemption early and routes to onGuestSlot`() {
        var hiddenApiCalled = false
        var hostCreated = false
        var guestSlot: Int? = null

        val role = ApplicationProcessRouter.onAttachBaseContext(
            processName = "com.modlab.sandbox:p7",
            hostPackageName = "com.modlab.sandbox",
            exemptHiddenApis = { hiddenApiCalled = true },
        )
        ApplicationProcessRouter.onCreate(
            role = role,
            onHostMain = { hostCreated = true },
            onGuestSlot = { guestSlot = it },
        )

        assertEquals(ProcessRole.GuestSlot(7), role)
        assertTrue(hiddenApiCalled)
        assertFalse(hostCreated)
        assertEquals(7, guestSlot)
    }

    @Test
    fun `isolated slot process exempts hidden APIs and skips both host and normal guest slot init`() {
        var hiddenApiCalled = false
        var hostCreated = false
        var guestSlot: Int? = null

        val role = ApplicationProcessRouter.onAttachBaseContext(
            processName = "com.modlab.sandbox:iso2",
            hostPackageName = "com.modlab.sandbox",
            exemptHiddenApis = { hiddenApiCalled = true },
        )
        ApplicationProcessRouter.onCreate(
            role = role,
            onHostMain = { hostCreated = true },
            onGuestSlot = { guestSlot = it },
        )

        assertEquals(ProcessRole.IsolatedSlot(2), role)
        assertTrue(hiddenApiCalled)
        assertFalse(hostCreated)
        assertEquals(null, guestSlot)
        assertEquals(
            ProcessRole.IsolatedSlot(1),
            ProcessRole.resolve("com.modlab.sandbox:iso1:inst0", "com.modlab.sandbox"),
        )
    }
}
