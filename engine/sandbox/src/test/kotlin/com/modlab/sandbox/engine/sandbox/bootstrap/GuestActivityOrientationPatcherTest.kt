package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent
import android.content.pm.ActivityInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.process.IntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.sandbox.process.StubIntentEnvelope
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import com.modlab.sandbox.engine.sandbox.process.activityLaneForTarget
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestActivityOrientationPatcherTest {
    @Test
    fun `StubComponentNames formats and parses StubLandscapeActivity slot indices`() {
        val className = StubComponentNames.stubLandscapeActivityClassName(5)
        assertEquals("com.modlab.sandbox.engine.sandbox.stub.StubLandscapeActivity\$P5", className)
        assertEquals(5, StubComponentNames.parseSlotIndexFromClassName(className))
        assertEquals(5, StubComponentNames.parseActivitySlotIndexFromClassName(className))
    }

    @Test
    fun `StubIntentRewriter routes non-translucent landscape activities to StubLandscapeActivity`() {
        val carrier = CapturingIntentCarrier()
        val rewriter = StubIntentRewriter("com.modlab.sandbox", carrier)
        val landscapeOrientations = listOf(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
        )

        landscapeOrientations.forEachIndexed { index, orientation ->
            val result = rewriter.rewriteActivityIntent(
                targetIntent = mockk(relaxed = true),
                slotIndex = index,
                targetPackageName = "com.example.game",
                targetClassName = "com.example.game.MainActivity",
                isTranslucent = false,
                screenOrientation = orientation,
            )
            assertInstanceOf(AppResult.Success::class.java, result)
            assertEquals(
                StubComponentNames.stubLandscapeActivityClassName(
                    index,
                    StubComponentNames.activityLaneForTarget("com.example.game.MainActivity"),
                ),
                carrier.lastEnvelope?.stubClassName,
            )
        }
    }

    @Test
    fun `StubIntentRewriter prioritizes translucent stub over landscape and standard for portrait`() {
        val carrier = CapturingIntentCarrier()
        val rewriter = StubIntentRewriter("com.modlab.sandbox", carrier)

        rewriter.rewriteActivityIntent(
            targetIntent = mockk(relaxed = true),
            slotIndex = 2,
            targetPackageName = "com.example.game",
            targetClassName = "com.example.game.OverlayDialog",
            isTranslucent = true,
            screenOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        )
        assertEquals(
            StubComponentNames.stubTranslucentActivityClassName(
                2,
                StubComponentNames.activityLaneForTarget("com.example.game.OverlayDialog"),
            ),
            carrier.lastEnvelope?.stubClassName,
        )

        rewriter.rewriteActivityIntent(
            targetIntent = mockk(relaxed = true),
            slotIndex = 2,
            targetPackageName = "com.example.app",
            targetClassName = "com.example.app.PortraitActivity",
            isTranslucent = false,
            screenOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        )
        assertEquals(
            StubComponentNames.stubActivityClassName(
                2,
                StubComponentNames.activityLaneForTarget("com.example.app.PortraitActivity"),
            ),
            carrier.lastEnvelope?.stubClassName,
        )
    }

    @Test
    fun `applyOrientationSafely syncs declared orientation and skips unspecified or already matching`() {
        var applied: Int? = null
        val synced = GuestActivityOrientationPatcher.applyOrientationSafely(
            targetOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            currentOrientationProvider = { ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE },
            orientationSetter = { applied = it },
        )
        assertTrue(synced)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, applied)

        var skippedCalled = false
        assertFalse(
            GuestActivityOrientationPatcher.applyOrientationSafely(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                currentOrientationProvider = { ActivityInfo.SCREEN_ORIENTATION_PORTRAIT },
                orientationSetter = { skippedCalled = true },
            ),
        )
        assertFalse(skippedCalled)

        assertFalse(
            GuestActivityOrientationPatcher.applyOrientationSafely(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                currentOrientationProvider = { ActivityInfo.SCREEN_ORIENTATION_PORTRAIT },
                orientationSetter = { skippedCalled = true },
            ),
        )
        assertFalse(skippedCalled)
    }

    @Test
    fun `applyOrientationSafely catches translucent IllegalStateException gracefully`() {
        val result = GuestActivityOrientationPatcher.applyOrientationSafely(
            targetOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            currentOrientationProvider = { ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED },
            orientationSetter = {
                throw IllegalStateException("Only fullscreen opaque activities can request orientation")
            },
        )
        assertFalse(result)
    }

    @Test
    fun `buildOrientationMap includes only activities with explicit screenOrientation`() {
        val record = VirtualPackageRecord(
            packageName = "com.example.game",
            label = "Game",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "/tmp/base.apk",
            nativeLibDir = "/tmp/lib",
            components = listOf(
                VirtualComponentRecord(
                    packageName = "com.example.game",
                    className = "com.example.game.MainActivity",
                    kind = VirtualComponentKind.ACTIVITY,
                    screenOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                ),
                VirtualComponentRecord(
                    packageName = "com.example.game",
                    className = "com.example.game.FlexibleActivity",
                    kind = VirtualComponentKind.ACTIVITY,
                    screenOrientation = VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
                ),
                VirtualComponentRecord(
                    packageName = "com.example.game",
                    className = "com.example.game.BgService",
                    kind = VirtualComponentKind.SERVICE,
                    screenOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                ),
            ),
        )

        val map = GuestActivityOrientationPatcher.buildOrientationMap(record)

        assertEquals(
            mapOf("com.example.game.MainActivity" to ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
            map,
        )
    }

    private class CapturingIntentCarrier : IntentCarrierBridge {
        var lastEnvelope: StubIntentEnvelope? = null

        override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent {
            lastEnvelope = envelope
            return targetIntent
        }

        override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? = null

        override fun readTargetComponent(intent: Intent): Pair<String, String>? = null

        override fun readAction(intent: Intent): String? = null

        override fun readFlags(intent: Intent): Int = 0
    }
}
