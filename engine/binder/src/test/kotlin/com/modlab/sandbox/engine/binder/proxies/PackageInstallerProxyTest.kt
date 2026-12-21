package com.modlab.sandbox.engine.binder.proxies

import android.app.AppOpsManager
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.IInterface
import android.os.ParcelFileDescriptor
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Method
import java.lang.reflect.Proxy

class PackageInstallerProxyTest {
    private interface FakeSession : IInterface {
        fun openWrite(name: String, offsetBytes: Long, lengthBytes: Long): ParcelFileDescriptor?

        fun getNames(): Array<String>

        fun commit(statusReceiver: IntentSender?, forTransferred: Boolean)

        fun abandon()
    }

    private interface FakeInstaller {
        fun createSession(params: PackageInstaller.SessionParams?, installerPackageName: String?, userId: Int): Int

        fun openSession(sessionId: Int): FakeSession?

        fun abandonSession(sessionId: Int)
    }

    private interface FakePackageManager {
        fun canRequestPackageInstalls(packageName: String, userId: Int): Boolean

        fun getPackageInstaller(): FakeInstaller
    }

    private interface FakeAppOps {
        fun checkOperation(code: Int, uid: Int, packageName: String): Int
    }

    @Test
    fun `PackageManagerProxy grants canRequestPackageInstalls for guest and wraps IPackageInstaller`() {
        val binderCtx = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.example.guest",
            userId = 2,
        )
        val mockPfd = mockk<ParcelFileDescriptor>(relaxed = true)
        val mockSender = mockk<IntentSender>(relaxed = true)
        var committedId = -1
        var committedSender: IntentSender? = null
        var abandonedId = -1

        val delegate = object : VirtualPackageInstallerDelegate {
            override fun createSession(
                params: PackageInstaller.SessionParams?,
                installerPackageName: String?,
                userId: Int,
            ): Int = 0x4000_0001

            override fun isVirtualSession(sessionId: Int): Boolean = sessionId == 0x4000_0001

            override fun openWrite(
                sessionId: Int,
                name: String,
                offsetBytes: Long,
                lengthBytes: Long,
            ): ParcelFileDescriptor = mockPfd

            override fun openRead(sessionId: Int, name: String): ParcelFileDescriptor? = null

            override fun getNames(sessionId: Int): Array<String> = arrayOf("base.apk")

            override fun removeSplit(sessionId: Int, splitName: String) = Unit

            override fun commitSession(sessionId: Int, statusReceiver: IntentSender?) {
                committedId = sessionId
                committedSender = statusReceiver
            }

            override fun abandonSession(sessionId: Int) {
                abandonedId = sessionId
            }
        }
        val rawInstaller = mockk<FakeInstaller>(relaxed = true)
        val rawPm = mockk<FakePackageManager>(relaxed = true) {
            every { canRequestPackageInstalls(any(), any()) } returns false
            every { getPackageInstaller() } returns rawInstaller
        }
        val installerProxy = PackageInstallerProxy(binderCtx, delegate)
        val pmProxy = PackageManagerProxy(
            binderContext = binderCtx,
            serviceManagerHook = mockk<ServiceManagerHook>(relaxed = true),
            packageInstallerProxy = installerProxy,
        )
        val wrappedPm = createProxy(pmProxy, rawPm, FakePackageManager::class.java)

        assertTrue(wrappedPm.canRequestPackageInstalls("com.example.guest", 0))
        verify(exactly = 0) { rawPm.canRequestPackageInstalls("com.example.guest", any()) }

        val wrappedInstaller = wrappedPm.getPackageInstaller()
        assertTrue(Proxy.isProxyClass(wrappedInstaller.javaClass))
        val sessionId = wrappedInstaller.createSession(null, "com.example.guest", 0)
        assertEquals(0x4000_0001, sessionId)

        val session = wrappedInstaller.openSession(sessionId)!!
        val sessionBinder = session.asBinder()
        assertEquals("android.content.pm.IPackageInstallerSession", sessionBinder.interfaceDescriptor)
        assertSame(session, sessionBinder.queryLocalInterface("android.content.pm.IPackageInstallerSession"))
        assertNull(sessionBinder.queryLocalInterface("android.content.pm.OtherInterface"))
        assertSame(mockPfd, session.openWrite("base.apk", 0L, 128L))
        assertArrayEquals(arrayOf("base.apk"), session.getNames())
        session.commit(mockSender, false)
        assertEquals(0x4000_0001, committedId)
        assertSame(mockSender, committedSender)

        wrappedInstaller.abandonSession(sessionId)
        assertEquals(0x4000_0001, abandonedId)
        verify(exactly = 0) { rawInstaller.createSession(any(), any(), any()) }
    }

    @Test
    fun `AppOpsManagerProxy allows OP_REQUEST_INSTALL_PACKAGES without calling system`() {
        val binderCtx = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.example.guest",
        )
        val rawOps = mockk<FakeAppOps>(relaxed = true) {
            every { checkOperation(any(), any(), any()) } returns AppOpsManager.MODE_ERRORED
        }
        val opsProxy = AppOpsManagerProxy(binderCtx, mockk<ServiceManagerHook>(relaxed = true))
        val wrappedOps = createProxy(opsProxy, rawOps, FakeAppOps::class.java)

        val mode = wrappedOps.checkOperation(66, 10200, "com.example.guest")
        assertEquals(AppOpsManager.MODE_ALLOWED, mode)
        verify(exactly = 0) { rawOps.checkOperation(66, any(), any()) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> createProxy(proxy: AbstractBinderProxy, target: Any, iface: Class<T>): T {
        val invoke = AbstractBinderProxy::class.java.getDeclaredMethod(
            "invokeOnTarget",
            Any::class.java,
            Any::class.java,
            Method::class.java,
            Array<Any?>::class.java,
        )
        invoke.isAccessible = true
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(iface)) { p, m, args ->
            invoke.invoke(proxy, target, p, m, args)
        } as T
    }
}
