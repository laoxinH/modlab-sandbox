package com.modlab.sandbox.engine.binder

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.IInterface
import android.view.inputmethod.EditorInfo
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.proxies.AlarmManagerProxy
import com.modlab.sandbox.engine.binder.proxies.AutofillManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ContentServiceProxy
import com.modlab.sandbox.engine.binder.proxies.InputMethodManagerProxy
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutofillAndInputMethodProxyTest {
    interface FakeIResultReceiver {
        fun send(resultCode: Int, resultData: Bundle?)
    }

    private class RecordingIResultReceiver : FakeIResultReceiver {
        var receivedCode: Int? = null
        var sendCount: Int = 0

        override fun send(resultCode: Int, resultData: Bundle?) {
            receivedCode = resultCode
            sendCount++
        }
    }

    private interface FakeAutofillService : IInterface {
        fun addClient(client: Any?, component: ComponentName, userId: Int, result: FakeIResultReceiver)

        fun startSession(token: IBinder?, component: ComponentName, pkg: String, result: FakeIResultReceiver)

        fun updateSession(sessionId: Int, pkg: String, component: ComponentName): Boolean
    }

    private interface FakeInputMethodService : IInterface {
        fun startInputOrWindowGainedFocus(
            startInputReason: Int,
            pkg: String,
            attribute: EditorInfo,
            userId: Int,
        ): Boolean

        fun futureAndroid17ImeCall(attribute: EditorInfo, pkg: String): String
    }

    private interface FakeContentService : IInterface {
        fun registerContentObserver(uri: Uri, notifyForDescendants: Boolean, pkg: String)

        fun notifyChange(uri: Uri, pkg: String)
    }

    private interface FakeAlarmService : IInterface {
        fun set(callingPackage: String, type: Int, triggerAtMillis: Long)

        fun canScheduleExactAlarms(packageName: String): Boolean
    }

    @Test
    fun `AutofillManagerProxy completes IResultReceiver immediately to prevent 5000ms ANR`() {
        val context = BinderContext(hostPackageName = "com.modlab.sandbox", guestPackageName = "tv.danmaku.bili")
        val target = mockk<FakeAutofillService>(relaxed = true)
        val proxy = AutofillManagerProxy(context)
        val wrapped = (proxy.createProxyForTarget(target) as com.modlab.sandbox.core.error.AppResult.Success).data
            as FakeAutofillService

        val addReceiver = RecordingIResultReceiver()
        val guestComp = mockk<ComponentName>(relaxed = true)
        every { guestComp.packageName } returns "tv.danmaku.bili"
        every { guestComp.className } returns "tv.danmaku.bili.LoginActivity"

        wrapped.addClient(null, guestComp, 0, addReceiver)
        assertEquals(1, addReceiver.sendCount)
        assertEquals(AutofillManagerProxy.RESULT_DISABLED, addReceiver.receivedCode)

        val sessionReceiver = RecordingIResultReceiver()
        wrapped.startSession(null, guestComp, "tv.danmaku.bili", sessionReceiver)
        assertEquals(1, sessionReceiver.sendCount)
        assertEquals(AutofillManagerProxy.NO_SESSION, sessionReceiver.receivedCode)

        verify(exactly = 0) { target.addClient(any(), any(), any(), any()) }
        verify(exactly = 0) { target.startSession(any(), any(), any(), any()) }
    }

    @Test
    fun `AutofillManagerProxy degrades SecurityException on updateSession cleanly`() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "tv.danmaku.bili",
            onDiagnostic = diagnostics::add,
        )
        val target = mockk<FakeAutofillService>()
        every { target.updateSession(any(), any(), any()) } throws SecurityException("uid mismatch")
        val proxy = AutofillManagerProxy(context)
        val wrapped = (proxy.createProxyForTarget(target) as com.modlab.sandbox.core.error.AppResult.Success).data
            as FakeAutofillService

        val comp = mockk<ComponentName>(relaxed = true)
        every { comp.packageName } returns "com.modlab.sandbox"
        every { comp.className } returns "Stub"

        assertFalse(wrapped.updateSession(7, "tv.danmaku.bili", comp))
        assertEquals(1, diagnostics.size)
        assertEquals(BinderErrorCodes.SECURITY_DEGRADED, diagnostics.single().code)
    }

    @Test
    fun `InputMethodManagerProxy rewrites EditorInfo packageName and string args by type`() {
        val context = BinderContext(hostPackageName = "com.modlab.sandbox", guestPackageName = "tv.danmaku.bili")
        var observedStartPkg: String? = null
        var observedEditorPkg: String? = null
        var observedFutureEditorPkg: String? = null
        val target = object : FakeInputMethodService {
            override fun asBinder(): IBinder = mockk(relaxed = true)

            override fun startInputOrWindowGainedFocus(
                startInputReason: Int,
                pkg: String,
                attribute: EditorInfo,
                userId: Int,
            ): Boolean {
                observedStartPkg = pkg
                observedEditorPkg = attribute.packageName
                return true
            }

            override fun futureAndroid17ImeCall(attribute: EditorInfo, pkg: String): String {
                observedFutureEditorPkg = attribute.packageName
                return pkg
            }
        }
        val proxy = InputMethodManagerProxy(context)
        val wrapped = (proxy.createProxyForTarget(target) as com.modlab.sandbox.core.error.AppResult.Success).data
            as FakeInputMethodService

        val editorInfo = EditorInfo().apply { packageName = "tv.danmaku.bili" }
        assertTrue(wrapped.startInputOrWindowGainedFocus(1, "tv.danmaku.bili", editorInfo, 0))
        assertEquals("com.modlab.sandbox", observedStartPkg)
        assertEquals("com.modlab.sandbox", observedEditorPkg)
        assertEquals("com.modlab.sandbox", editorInfo.packageName)

        val futureEditor = EditorInfo().apply { packageName = "tv.danmaku.bili" }
        assertEquals("com.modlab.sandbox", wrapped.futureAndroid17ImeCall(futureEditor, "tv.danmaku.bili"))
        assertEquals("com.modlab.sandbox", observedFutureEditorPkg)
    }

    @Test
    fun `ContentServiceProxy suppresses unmapped guest private URIs instead of failing`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "tv.danmaku.bili",
            authorityMappings = emptyMap(),
        )
        val target = mockk<FakeContentService>(relaxed = true)
        val proxy = ContentServiceProxy(context)
        val wrapped = (proxy.createProxyForTarget(target) as com.modlab.sandbox.core.error.AppResult.Success).data
            as FakeContentService

        val privateUri = mockk<Uri>()
        every { privateUri.authority } returns "tv.danmaku.bili.XprefProvider"

        wrapped.registerContentObserver(privateUri, true, "tv.danmaku.bili")
        wrapped.notifyChange(privateUri, "tv.danmaku.bili")

        verify(exactly = 0) { target.registerContentObserver(any(), any(), any()) }
        verify(exactly = 0) { target.notifyChange(any(), any()) }
    }

    @Test
    fun `AlarmManagerProxy rewrites callingPackage and degrades SecurityException`() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "tv.danmaku.bili",
            onDiagnostic = diagnostics::add,
        )
        var capturedPkg: String? = null
        val target = object : FakeAlarmService {
            override fun asBinder(): IBinder = mockk(relaxed = true)

            override fun set(callingPackage: String, type: Int, triggerAtMillis: Long) {
                capturedPkg = callingPackage
            }

            override fun canScheduleExactAlarms(packageName: String): Boolean = throw SecurityException("exact denied")
        }
        val proxy = AlarmManagerProxy(context)
        val wrapped = (proxy.createProxyForTarget(target) as com.modlab.sandbox.core.error.AppResult.Success).data
            as FakeAlarmService

        wrapped.set("tv.danmaku.bili", 2, 12345L)
        assertEquals("com.modlab.sandbox", capturedPkg)
        assertFalse(wrapped.canScheduleExactAlarms("tv.danmaku.bili"))
        assertEquals(1, diagnostics.size)
        assertEquals(BinderErrorCodes.SECURITY_DEGRADED, diagnostics.single().code)
    }
}
