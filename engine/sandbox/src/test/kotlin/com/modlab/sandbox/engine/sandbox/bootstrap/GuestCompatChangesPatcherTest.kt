package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.common.logging.LogLevel
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestCompatChangesPatcher.CHANGE_DISABLE_OPT_OUT_EDGE_TO_EDGE
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestCompatChangesPatcher.CHANGE_ENFORCE_EDGE_TO_EDGE
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestCompatChangesPatcher.CompatChangesBridge
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestCompatChangesPatcher.Status
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestCompatChangesPatcherTest {
    private class FakeBridge(
        private val existingDisabled: LongArray? = null,
        private val existingLoggable: LongArray? = null,
        private val twoArgResult: Boolean = true,
        private val oneArgResult: Boolean = true,
        private val overwriteResult: Boolean = true,
        private val enforceEnabledAfter: Boolean? = false,
    ) : CompatChangesBridge {
        var calls: Int = 0
        var installedDisabled: LongArray? = null
        var installedLoggable: LongArray? = null
        var boundSyncedDisabled: LongArray? = null

        override fun readCurrentCallbacks(): Any = Any()

        override fun readDisabledChanges(callbacks: Any?): LongArray? {
            calls++
            return existingDisabled
        }

        override fun readLoggableChanges(callbacks: Any?): LongArray? = existingLoggable

        override fun installTwoArg(disabled: LongArray, loggable: LongArray): Boolean {
            if (!twoArgResult) return false
            installedDisabled = disabled
            installedLoggable = loggable
            return true
        }

        override fun installOneArg(disabled: LongArray): Boolean {
            if (!oneArgResult) return false
            installedDisabled = disabled
            return true
        }

        override fun overwriteLiveDisabledChanges(callbacks: Any?, disabled: LongArray): Boolean {
            if (!overwriteResult) return false
            installedDisabled = disabled
            return true
        }

        override fun syncBoundApplicationDisabledChanges(disabled: LongArray): Boolean {
            boundSyncedDisabled = disabled
            return true
        }

        override fun isChangeEnabled(changeId: Long): Boolean? =
            if (changeId == CHANGE_ENFORCE_EDGE_TO_EDGE) enforceEnabledAfter else null
    }

    @Test
    fun `requiredDisabledChangeIds maps targetSdk 0, 23, 34, 35, and 36 accurately`() {
        assertArrayEquals(LongArray(0), GuestCompatChangesPatcher.requiredDisabledChangeIds(0))
        assertArrayEquals(
            longArrayOf(CHANGE_ENFORCE_EDGE_TO_EDGE, CHANGE_DISABLE_OPT_OUT_EDGE_TO_EDGE),
            GuestCompatChangesPatcher.requiredDisabledChangeIds(23),
        )
        assertArrayEquals(
            longArrayOf(CHANGE_ENFORCE_EDGE_TO_EDGE, CHANGE_DISABLE_OPT_OUT_EDGE_TO_EDGE),
            GuestCompatChangesPatcher.requiredDisabledChangeIds(34),
        )
        assertArrayEquals(
            longArrayOf(CHANGE_DISABLE_OPT_OUT_EDGE_TO_EDGE),
            GuestCompatChangesPatcher.requiredDisabledChangeIds(35),
        )
        assertArrayEquals(LongArray(0), GuestCompatChangesPatcher.requiredDisabledChangeIds(36))
    }

    @Test
    fun `skips pre-API-35 and invalid targetSdk without touching bridge`() {
        val bridge = FakeBridge()
        val preApi35 = GuestCompatChangesPatcher.alignForGuestTargetSdk(34, sdkInt = 34, bridge = bridge)
        assertEquals(Status.SKIPPED_PRE_API35, preApi35.status)
        assertEquals(0, bridge.calls)

        val invalidSdk = GuestCompatChangesPatcher.alignForGuestTargetSdk(0, sdkInt = 36, bridge = bridge)
        assertEquals(Status.SKIPPED_INVALID_TARGET_SDK, invalidSdk.status)
        assertEquals(0, bridge.calls)

        val modern36 = GuestCompatChangesPatcher.alignForGuestTargetSdk(
            guestTargetSdk = 36,
            sdkInt = 36,
            bridge = FakeBridge(enforceEnabledAfter = true),
        )
        assertEquals(Status.SKIPPED_NO_CHANGES_NEEDED, modern36.status)
        assertEquals(true, modern36.enforceEdgeToEdgeEnabled)
    }

    @Test
    fun `merges unsorted duplicates and guards null loggableChanges with empty array`() {
        val bridge = FakeBridge(
            existingDisabled = longArrayOf(500L, CHANGE_ENFORCE_EDGE_TO_EDGE, 100L, 500L),
            existingLoggable = null,
            enforceEnabledAfter = false,
        )
        val result = GuestCompatChangesPatcher.alignForGuestTargetSdk(34, sdkInt = 36, bridge = bridge)

        assertEquals(Status.APPLIED, result.status)
        assertEquals("install(long[],long[])", result.methodUsed)
        assertEquals(false, result.enforceEdgeToEdgeEnabled)
        assertArrayEquals(
            longArrayOf(100L, 500L, CHANGE_ENFORCE_EDGE_TO_EDGE, CHANGE_DISABLE_OPT_OUT_EDGE_TO_EDGE),
            bridge.installedDisabled,
        )
        assertArrayEquals(bridge.installedDisabled, bridge.boundSyncedDisabled)
        assertNotNull(bridge.installedLoggable)
        assertEquals(0, bridge.installedLoggable?.size)
    }

    @Test
    fun `falls back from two-arg install to one-arg, field overwrite, and FAILED`() {
        val oneArgBridge = FakeBridge(twoArgResult = false, oneArgResult = true)
        val oneArgRes = GuestCompatChangesPatcher.alignForGuestTargetSdk(34, sdkInt = 35, bridge = oneArgBridge)
        assertEquals(Status.APPLIED, oneArgRes.status)
        assertEquals("install(long[])", oneArgRes.methodUsed)
        assertArrayEquals(oneArgBridge.installedDisabled, oneArgBridge.boundSyncedDisabled)

        val fieldBridge = FakeBridge(twoArgResult = false, oneArgResult = false, overwriteResult = true)
        val fieldRes = GuestCompatChangesPatcher.alignForGuestTargetSdk(34, sdkInt = 35, bridge = fieldBridge)
        assertEquals(Status.APPLIED, fieldRes.status)
        assertEquals("field:mDisabledChanges", fieldRes.methodUsed)
        assertArrayEquals(fieldBridge.installedDisabled, fieldBridge.boundSyncedDisabled)

        val logs = mutableListOf<String>()
        val logger = object : ModLabLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                fields: Map<String, String>,
                throwable: Throwable?,
            ) {
                logs.add("${level.name}:$message")
            }
        }
        val failBridge = FakeBridge(twoArgResult = false, oneArgResult = false, overwriteResult = false)
        val failRes = GuestCompatChangesPatcher.alignForGuestTargetSdk(34, logger, sdkInt = 35, bridge = failBridge)
        assertEquals(Status.FAILED, failRes.status)
        assertTrue(logs.any { it.startsWith("WARN:") })
    }
}
