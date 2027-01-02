package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import android.net.Uri
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

class UriPermissionGrantAndShareFallbackTest {
    interface FakeIActivityManager {
        fun grantUriPermission(caller: Any?, targetPkg: String, uri: Uri, modeFlags: Int)

        fun revokeUriPermission(caller: Any?, targetPkg: String, uri: Uri, modeFlags: Int)

        fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int
    }

    interface FakeIUriGrantsManager {
        fun grantUriPermissionFromOwner(
            owner: Any?,
            fromUid: Int,
            targetPkg: String,
            uri: Uri,
            mode: Int,
            sourceUserId: Int,
            targetUserId: Int,
        )
    }

    interface FakeIActivityTaskManager {
        fun startActivity(callingPackage: String, intent: Intent): Int
    }

    @Test
    fun `ActivityManagerProxy rewrites Uri and degrades grantUriPermission SecurityException`() {
        val rawUri = mockk<Uri>()
        val stubUri = mockk<Uri>()
        val errors = mutableListOf<String>()
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.guest.app",
            onDiagnostic = { errors.add(it.code) },
        )
        val cpProxy = ContentProviderProxy(
            binderContext = context,
            uriTransformer = fixedTransformer(rawUri, stubUri),
        )
        var capturedUri: Uri? = null
        val target = object : FakeIActivityManager {
            override fun grantUriPermission(caller: Any?, targetPkg: String, uri: Uri, modeFlags: Int) {
                capturedUri = uri
                throw SecurityException("Provider does not allow granting of Uri permissions")
            }

            override fun revokeUriPermission(caller: Any?, targetPkg: String, uri: Uri, modeFlags: Int) {
                capturedUri = uri
            }

            override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int {
                capturedUri = uri
                return 0
            }
        }
        val amProxy = ActivityManagerProxy(context, ServiceManagerHook.Default, contentProviderProxy = cpProxy)
        val rawProxy = createProxy(amProxy, target, FakeIActivityManager::class.java)

        rawProxy.grantUriPermission(null, "com.external.viewer", rawUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertSame(stubUri, capturedUri)
        assertEquals(listOf(BinderErrorCodes.SECURITY_DEGRADED), errors)

        capturedUri = null
        rawProxy.checkUriPermission(rawUri, 100, 1000, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertSame(stubUri, capturedUri)
    }

    @Test
    fun `UriGrantsManagerProxy rewrites Uri on grantUriPermissionFromOwner and degrades SecurityException`() {
        val rawUri = mockk<Uri>()
        val stubUri = mockk<Uri>()
        val errors = mutableListOf<String>()
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.guest.app",
            onDiagnostic = { errors.add(it.code) },
        )
        var capturedUri: Uri? = null
        val target = object : FakeIUriGrantsManager {
            override fun grantUriPermissionFromOwner(
                owner: Any?,
                fromUid: Int,
                targetPkg: String,
                uri: Uri,
                mode: Int,
                sourceUserId: Int,
                targetUserId: Int,
            ) {
                capturedUri = uri
                throw SecurityException("URI grant rejected")
            }
        }
        val proxy = UriGrantsManagerProxy(context, ServiceManagerHook.Default, fixedTransformer(rawUri, stubUri))
        val rawProxy = createProxy(proxy, target, FakeIUriGrantsManager::class.java)

        rawProxy.grantUriPermissionFromOwner(null, 1000, "com.ext", rawUri, 1, 0, 0)
        assertSame(stubUri, capturedUri)
        assertEquals(listOf(BinderErrorCodes.SECURITY_DEGRADED), errors)
    }

    @Test
    fun `ActivityTaskManagerProxy strips grant flags and retries once on URI SecurityException`() {
        val original = mockk<Intent>(relaxed = true)
        val stripped = mockk<Intent>(relaxed = true)
        val errors = mutableListOf<String>()
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.guest.app",
            onDiagnostic = { errors.add(it.code) },
        )
        val seenIntents = mutableListOf<Intent>()
        val target = object : FakeIActivityTaskManager {
            override fun startActivity(callingPackage: String, intent: Intent): Int {
                seenIntents.add(intent)
                if (seenIntents.size == 1) {
                    throw SecurityException("UID 10426 does not have permission to content://com.guest.fp/a.txt")
                }
                return 0
            }
        }
        val adapter = object : UriPermissionGrantHelper.GrantFlagStripAdapter {
            override fun stripGrantFlagsFromIntent(intent: Intent, maxDepth: Int): Intent? =
                if (intent === original) stripped else null
        }
        val atmProxy = ActivityTaskManagerProxy(context, ServiceManagerHook.Default, grantFlagStripAdapter = adapter)
        val rawProxy = createProxy(atmProxy, target, FakeIActivityTaskManager::class.java)

        assertEquals(0, rawProxy.startActivity("com.guest.app", original))
        assertEquals(listOf(original, stripped), seenIntents)
        assertEquals(listOf(BinderErrorCodes.SECURITY_DEGRADED), errors)
    }

    @Test
    fun `ActivityTaskManagerProxy rethrows unrelated SecurityException without retrying`() {
        val original = mockk<Intent>(relaxed = true)
        val context = BinderContext("com.modlab.sandbox", "com.guest.app")
        var strippedCalled = false
        val target = object : FakeIActivityTaskManager {
            override fun startActivity(callingPackage: String, intent: Intent): Int =
                throw SecurityException("Caller is missing android.permission.CAMERA")
        }
        val adapter = object : UriPermissionGrantHelper.GrantFlagStripAdapter {
            override fun stripGrantFlagsFromIntent(intent: Intent, maxDepth: Int): Intent? {
                strippedCalled = true
                return mockk(relaxed = true)
            }
        }
        val atmProxy = ActivityTaskManagerProxy(context, ServiceManagerHook.Default, grantFlagStripAdapter = adapter)
        val rawProxy = createProxy(atmProxy, target, FakeIActivityTaskManager::class.java)

        assertThrows(SecurityException::class.java) {
            rawProxy.startActivity("com.guest.app", original)
        }
        assertFalse(strippedCalled)
    }

    @Test
    fun `rewriteUriArgs handles Uri arrays and lists cleanly`() {
        val a = mockk<Uri>()
        val b = mockk<Uri>()
        val aMapped = mockk<Uri>()
        val mapper: (Uri) -> Uri = { uri -> if (uri === a) aMapped else uri }
        val array = arrayOf(a, b)
        val list = listOf(a, b)
        val args: Array<Any?> = arrayOf(array, list, "keep")

        assertTrue(UriPermissionGrantHelper.rewriteUriArgs(args, mapper))
        assertSame(aMapped, array[0])
        assertSame(b, array[1])
        val rewrittenList = args[1] as List<*>
        assertSame(aMapped, rewrittenList[0])
        assertSame(b, rewrittenList[1])
        assertFalse(UriPermissionGrantHelper.rewriteUriArgs(arrayOf(b, "x"), mapper))
    }

    private fun fixedTransformer(from: Uri, to: Uri): ContentProviderUriTransformer =
        object : ContentProviderUriTransformer {
            override fun encodeGuestUri(uri: Uri): Uri = if (uri === from) to else uri

            override fun decodeStubUri(uri: Uri): Uri = if (uri === to) from else uri
        }

    @Suppress("UNCHECKED_CAST")
    private fun <T> createProxy(proxy: AbstractBinderProxy, target: Any, iface: Class<T>): T {
        val invoke = AbstractBinderProxy::class.java.getDeclaredMethod(
            "invokeOnTarget",
            Any::class.java,
            Any::class.java,
            java.lang.reflect.Method::class.java,
            Array<Any?>::class.java,
        )
        invoke.isAccessible = true
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(iface)) { p, m, args ->
            try {
                invoke.invoke(proxy, target, p, m, args)
            } catch (ex: java.lang.reflect.InvocationTargetException) {
                throw ex.targetException ?: ex
            }
        } as T
    }
}
