package com.modlab.sandbox.engine.binder

import android.net.Uri
import android.os.Bundle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.proxies.ActivityTaskManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ContentProviderProxy
import com.modlab.sandbox.engine.binder.proxies.ContentProviderUriTransformer
import com.modlab.sandbox.engine.binder.proxies.WindowManagerProxy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Phase4BinderHardeningTest {
    private interface FakeAtm {
        fun registerScreenCaptureObserver(token: Any?, observer: Any?)

        fun unregisterScreenCaptureObserver(token: Any?, observer: Any?)
    }

    private interface FakeWm {
        fun registerScreenRecordingCallback(callback: Any?): Int

        fun unregisterScreenRecordingCallback(callback: Any?)
    }

    private interface FakeContentProvider {
        fun call(callingPkg: String, authority: String, method: String, arg: String?, extras: Bundle?): Bundle?
    }

    @Test
    fun `ActivityTaskManagerProxy degrades SecurityException on screen capture observer methods`() {
        val errors = mutableListOf<String>()
        val ctx = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.example.guest",
            onDiagnostic = { errors += it.code },
        )
        val proxy = ActivityTaskManagerProxy(ctx)
        val target = object : FakeAtm {
            override fun registerScreenCaptureObserver(token: Any?, observer: Any?): Unit =
                throw SecurityException("Permission Denial: requires DETECT_SCREEN_CAPTURE")

            override fun unregisterScreenCaptureObserver(token: Any?, observer: Any?): Unit =
                throw SecurityException("Permission Denial: requires DETECT_SCREEN_CAPTURE")
        }
        val wrapped = (proxy.createProxyForTarget(target) as AppResult.Success).data as FakeAtm

        wrapped.registerScreenCaptureObserver(null, null)
        wrapped.unregisterScreenCaptureObserver(null, null)

        assertEquals(2, errors.count { it == BinderErrorCodes.SECURITY_DEGRADED })
    }

    @Test
    fun `WindowManagerProxy degrades SecurityException on screen recording callback methods`() {
        val errors = mutableListOf<String>()
        val ctx = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.example.guest",
            onDiagnostic = { errors += it.code },
        )
        val proxy = WindowManagerProxy(ctx)
        val target = object : FakeWm {
            override fun registerScreenRecordingCallback(callback: Any?): Int =
                throw SecurityException("Permission Denial: requires DETECT_SCREEN_RECORDING")

            override fun unregisterScreenRecordingCallback(callback: Any?): Unit =
                throw SecurityException("Permission Denial: requires DETECT_SCREEN_RECORDING")
        }
        val wrapped = (proxy.createProxyForTarget(target) as AppResult.Success).data as FakeWm

        val state = wrapped.registerScreenRecordingCallback(null)
        wrapped.unregisterScreenRecordingCallback(null)

        assertEquals(0, state)
        assertEquals(2, errors.count { it == BinderErrorCodes.SECURITY_DEGRADED })
    }

    @Test
    fun `ContentProviderProxy rewrites call authority before package rewrite and passes paramTypes`() {
        val ctx = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.example.guest",
        )
        var observedParamTypes: List<Class<*>> = emptyList()
        var receivedCallingPkg: String? = null
        var receivedAuthority: String? = null

        val transformer = object : ContentProviderUriTransformer {
            override fun encodeGuestUri(uri: Uri): Uri = uri

            override fun decodeStubUri(uri: Uri): Uri = uri

            override fun rewriteCallArguments(
                methodName: String,
                args: Array<Any?>,
                paramTypes: Array<Class<*>>,
                targetGuestAuthority: String?,
            ): Array<Any?> {
                observedParamTypes = paramTypes.toList()
                val copy = args.copyOf()
                if (copy[1] == "com.example.guest") {
                    copy[1] = "com.modlab.sandbox.sandbox.stub.p0"
                }
                return copy
            }
        }
        val proxy = ContentProviderProxy(ctx, uriTransformer = transformer)
        val raw = object : FakeContentProvider {
            override fun call(
                callingPkg: String,
                authority: String,
                method: String,
                arg: String?,
                extras: Bundle?,
            ): Bundle? {
                receivedCallingPkg = callingPkg
                receivedAuthority = authority
                return null
            }
        }
        val wrapped = (proxy.wrap(raw, targetGuestAuthority = "com.example.guest") as AppResult.Success).data
            as FakeContentProvider

        wrapped.call("com.example.guest", "com.example.guest", "get_val", "k", null)

        assertNotNull(observedParamTypes)
        assertTrue(observedParamTypes.any { it == Bundle::class.java })
        assertEquals("com.modlab.sandbox", receivedCallingPkg)
        assertEquals("com.modlab.sandbox.sandbox.stub.p0", receivedAuthority)
    }
}
