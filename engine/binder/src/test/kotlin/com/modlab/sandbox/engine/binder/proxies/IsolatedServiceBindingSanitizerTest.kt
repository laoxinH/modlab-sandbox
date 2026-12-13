package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Method
import java.lang.reflect.Proxy

class IsolatedServiceBindingSanitizerTest {
    private class FakeServiceDispatcher {
        inner class InnerConnection
    }

    private interface FakeIActivityManager {
        @Suppress("LongParameterList")
        fun bindServiceInstance(
            caller: Any?,
            token: Any?,
            service: Intent,
            resolvedType: String?,
            connection: Any,
            flags: Long,
            instanceName: String?,
            callingPackage: String,
            userId: Int,
        ): Int

        @Suppress("LongParameterList")
        fun bindIsolatedService(
            service: Intent,
            resolvedType: String?,
            connection: Any,
            flags: Int,
            instanceName: String?,
            callingPackage: String,
            userId: Int,
        ): Int

        fun bindService(
            service: Intent,
            resolvedType: String?,
            connection: Any,
            flags: Long,
            callingPackage: String,
            userId: Int,
        ): Int
    }

    @Test
    fun `ActivityManagerProxy clears instanceName for virtual bindServiceInstance while keeping resolvedType`() {
        val virtualIntent = mockk<Intent>(relaxed = true)
        val stubIntent = mockk<Intent>(relaxed = true)
        var capturedIntent: Intent? = null
        var capturedResolvedType: String? = null
        var capturedInstanceName: String? = "unset"
        var capturedCallingPackage: String? = null

        val target = object : FakeIActivityManager {
            override fun bindServiceInstance(
                caller: Any?,
                token: Any?,
                service: Intent,
                resolvedType: String?,
                connection: Any,
                flags: Long,
                instanceName: String?,
                callingPackage: String,
                userId: Int,
            ): Int {
                capturedIntent = service
                capturedResolvedType = resolvedType
                capturedInstanceName = instanceName
                capturedCallingPackage = callingPackage
                return 1
            }

            override fun bindIsolatedService(
                service: Intent,
                resolvedType: String?,
                connection: Any,
                flags: Int,
                instanceName: String?,
                callingPackage: String,
                userId: Int,
            ): Int = 0

            override fun bindService(
                service: Intent,
                resolvedType: String?,
                connection: Any,
                flags: Long,
                callingPackage: String,
                userId: Int,
            ): Int = 0
        }
        val wrapped = createWrappedAm(target, virtualIntent, stubIntent)
        val innerConn = FakeServiceDispatcher().InnerConnection()

        val result = wrapped.bindServiceInstance(
            caller = null,
            token = null,
            service = virtualIntent,
            resolvedType = "application/octet-stream",
            connection = innerConn,
            flags = 1L,
            instanceName = "guest_iso_worker",
            callingPackage = "com.example.guest",
            userId = 0,
        )

        assertEquals(1, result)
        assertSame(stubIntent, capturedIntent)
        assertEquals("application/octet-stream", capturedResolvedType)
        assertNull(capturedInstanceName)
        assertEquals("com.modlab.sandbox", capturedCallingPackage)
    }

    @Test
    fun `ActivityManagerProxy preserves instanceName for external bindServiceInstance`() {
        val virtualIntent = mockk<Intent>(relaxed = true)
        val externalIntent = mockk<Intent>(relaxed = true)
        val stubIntent = mockk<Intent>(relaxed = true)
        var capturedInstanceName: String? = null
        var capturedCallingPackage: String? = null

        val target = object : FakeIActivityManager {
            override fun bindServiceInstance(
                caller: Any?,
                token: Any?,
                service: Intent,
                resolvedType: String?,
                connection: Any,
                flags: Long,
                instanceName: String?,
                callingPackage: String,
                userId: Int,
            ): Int {
                capturedInstanceName = instanceName
                capturedCallingPackage = callingPackage
                return 1
            }

            override fun bindIsolatedService(
                service: Intent,
                resolvedType: String?,
                connection: Any,
                flags: Int,
                instanceName: String?,
                callingPackage: String,
                userId: Int,
            ): Int = 0

            override fun bindService(
                service: Intent,
                resolvedType: String?,
                connection: Any,
                flags: Long,
                callingPackage: String,
                userId: Int,
            ): Int = 0
        }
        val wrapped = createWrappedAm(target, virtualIntent, stubIntent)

        wrapped.bindServiceInstance(
            caller = null,
            token = null,
            service = externalIntent,
            resolvedType = null,
            connection = Any(),
            flags = 1L,
            instanceName = "external_iso_worker",
            callingPackage = "com.example.guest",
            userId = 0,
        )

        assertEquals("external_iso_worker", capturedInstanceName)
        assertEquals("com.modlab.sandbox", capturedCallingPackage)
    }

    @Test
    fun `clearInstanceNameForVirtualStub clears bindIsolatedService and ignores regular bindService`() {
        val bindIsoMethod = FakeIActivityManager::class.java.methods.first { it.name == "bindIsolatedService" }
        val isoArgs = arrayOf<Any?>(
            mockk<Intent>(relaxed = true),
            "text/plain",
            FakeServiceDispatcher().InnerConnection(),
            1,
            "iso_0",
            "com.example.guest",
            0,
        )
        assertTrue(IsolatedServiceBindingSanitizer.clearInstanceNameForVirtualStub(bindIsoMethod, isoArgs))
        assertEquals("text/plain", isoArgs[1])
        assertNull(isoArgs[4])
        assertEquals("com.example.guest", isoArgs[5])

        // Re-running when already null is a safe no-op.
        assertFalse(IsolatedServiceBindingSanitizer.clearInstanceNameForVirtualStub(bindIsoMethod, isoArgs))

        val bindRegularMethod = FakeIActivityManager::class.java.methods.first { it.name == "bindService" }
        val regularArgs = arrayOf<Any?>(
            mockk<Intent>(relaxed = true),
            "text/plain",
            FakeServiceDispatcher().InnerConnection(),
            1L,
            "com.example.guest",
            0,
        )
        assertFalse(IsolatedServiceBindingSanitizer.clearInstanceNameForVirtualStub(bindRegularMethod, regularArgs))
        assertEquals("com.example.guest", regularArgs[4])
    }

    private fun createWrappedAm(
        target: FakeIActivityManager,
        virtualIntent: Intent,
        stubIntent: Intent,
    ): FakeIActivityManager {
        val proxy = ActivityManagerProxy(
            binderContext = BinderContext(
                hostPackageName = "com.modlab.sandbox",
                guestPackageName = "com.example.guest",
            ),
            serviceManagerHook = mockk<ServiceManagerHook>(relaxed = true),
            intentDelegate = ActivityServiceIntentDelegate { _, intent ->
                if (intent === virtualIntent) stubIntent else null
            },
        )
        val invoke = AbstractBinderProxy::class.java.getDeclaredMethod(
            "invokeOnTarget",
            Any::class.java,
            Any::class.java,
            Method::class.java,
            Array<Any?>::class.java,
        )
        invoke.isAccessible = true
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(FakeIActivityManager::class.java)) { p, m, args ->
            invoke.invoke(proxy, target, p, m, args)
        } as FakeIActivityManager
    }
}
