package com.modlab.sandbox.engine.binder.proxies

import android.app.AppOpsManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.storage.StorageVolume
import android.view.WindowManager
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderHookResult
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoreSystemServiceProxiesTest {
    private val diagnostics = mutableListOf<EngineError.Binder>()
    private val context = BinderContext(
        hostPackageName = HOST_PKG,
        guestPackageName = GUEST_PKG,
        userId = 0,
        hostUid = 10123,
        onDiagnostic = diagnostics::add,
    )

    private interface FakeProvider {
        fun asBinder(): IBinder

        fun query(pkg: String, selection: String): String

        fun call(pkg: String, method: String): String
    }

    private class FakeProviderHolder(@JvmField var provider: Any?)

    private interface FakeActivityManager {
        fun startService(intent: Intent, callingPkg: String): String

        fun getContentProvider(callingPkg: String, name: String): FakeProviderHolder
    }

    private interface FakeActivityTaskManager {
        fun startActivity(callingPkg: String, intent: Intent): Int

        fun startActivities(intents: Array<Intent>, callingPkg: String): Int
    }

    private interface FakeActivityClient {
        fun activityResumed(extraFlag: Int, token: IBinder, callingPkg: String)

        fun finishActivity(token: IBinder, resultCode: Int, callingPkg: String): Boolean
    }

    private interface FakePackageManager {
        fun getPackageInfo(packageName: String, flags: Long): String

        fun getActivityInfo(component: ComponentName, flags: Long): String

        fun resolveIntent(intent: Intent, resolvedType: String?): String
    }

    private interface FakeSecurityServices {
        fun checkPermission(perm: String, pkg: String, deviceId: Int): Int

        fun checkOperation(op: Int, uid: Int, pkg: String): Int

        fun finishOperation(op: Int, uid: Int, pkg: String)

        fun getVolumeList(uid: Int, pkg: String, flags: Int): Array<StorageVolume>

        fun mkdirs(pkg: String, path: String): Int

        fun registerContentObserver(pkg: String, notifyForDescendants: Boolean)

        fun enqueueNotificationWithTag(pkg: String, tag: String?, id: Int): String

        fun schedule(jobInfo: JobInfo, pkg: String): Int

        fun getUsers(excludeDying: Boolean): List<String>

        fun getApplicationRestrictions(pkg: String): String

        fun getActiveNetwork(pkg: String): Any?

        fun registerNetworkCallback(pkg: String): String
    }

    private interface FakeWindowSession {
        fun addToDisplayAsUser(pkg: String, attrs: WindowManager.LayoutParams): String
    }

    private interface FakeWindowManager {
        fun openSession(pkg: String): FakeWindowSession
    }

    @Test
    fun `ActivityManagerProxy delegates intents and wraps returned ContentProviderHolder`() {
        val rawBinder = mockk<IBinder>()
        val seenProviderPkgs = mutableListOf<String>()
        val rawProvider = object : FakeProvider {
            override fun asBinder(): IBinder = rawBinder
            override fun query(pkg: String, selection: String): String {
                seenProviderPkgs += pkg
                return "rows:$pkg"
            }
            override fun call(pkg: String, method: String): String = "call:$pkg"
        }
        val replacedIntent = mockk<Intent>(relaxed = true)
        val originalIntent = mockk<Intent>(relaxed = true)
        var capturedIntent: Intent? = null
        var capturedPkg: String? = null
        val target = object : FakeActivityManager {
            override fun startService(intent: Intent, callingPkg: String): String {
                capturedIntent = intent
                capturedPkg = callingPkg
                return "started"
            }

            override fun getContentProvider(callingPkg: String, name: String): FakeProviderHolder =
                FakeProviderHolder(rawProvider)
        }

        val cpProxy = ContentProviderProxy(context)
        val amProxy = ActivityManagerProxy(
            binderContext = context,
            contentProviderProxy = cpProxy,
            intentDelegate = { _, _ -> replacedIntent },
        )
        val service = (amProxy.createProxyForTarget(target) as AppResult.Success).data as FakeActivityManager

        assertEquals("started", service.startService(originalIntent, GUEST_PKG))
        assertSame(replacedIntent, capturedIntent)
        assertEquals(HOST_PKG, capturedPkg)

        val holder = service.getContentProvider(GUEST_PKG, "contacts")
        val wrappedProvider = holder.provider as FakeProvider
        assertNotSame(rawProvider, wrappedProvider)
        assertSame(rawBinder, wrappedProvider.asBinder())
        assertEquals("rows:$HOST_PKG", wrappedProvider.query(GUEST_PKG, "id=1"))
        assertEquals(listOf(HOST_PKG), seenProviderPkgs)
    }

    @Test
    fun `ActivityTaskManagerProxy rewrites single and array start intents via delegate`() {
        val stubIntent = mockk<Intent>(relaxed = true)
        val guestIntent = mockk<Intent>(relaxed = true)
        var capturedPkg: String? = null
        var capturedIntents: Array<Intent>? = null
        val target = object : FakeActivityTaskManager {
            override fun startActivity(callingPkg: String, intent: Intent): Int {
                capturedPkg = callingPkg
                return if (intent === stubIntent) 0 else -1
            }

            override fun startActivities(intents: Array<Intent>, callingPkg: String): Int {
                capturedIntents = intents
                return intents.size
            }
        }
        val atmProxy = ActivityTaskManagerProxy(context, startIntentDelegate = { _, _ -> stubIntent })
        val service = (atmProxy.createProxyForTarget(target) as AppResult.Success).data as FakeActivityTaskManager

        assertEquals(0, service.startActivity(GUEST_PKG, guestIntent))
        assertEquals(HOST_PKG, capturedPkg)
        val batch = arrayOf(guestIntent)
        assertEquals(1, service.startActivities(batch, GUEST_PKG))
        assertSame(stubIntent, capturedIntents!![0])
    }

    @Test
    fun `ActivityClientProxy installs via singleton adapter and dispatches token lifecycle callbacks`() {
        val token = mockk<IBinder>()
        val resumedTokens = mutableListOf<IBinder>()
        val finishedTokens = mutableListOf<IBinder>()
        var replacedController: Any? = null
        val rawController = object : FakeActivityClient {
            override fun activityResumed(extraFlag: Int, token: IBinder, callingPkg: String) = Unit
            override fun finishActivity(token: IBinder, resultCode: Int, callingPkg: String): Boolean = true
        }
        val adapter = object : ActivityClientSingletonAdapter {
            override fun getController(): AppResult<Any> = AppResult.Success(rawController)
            override fun replaceController(proxyController: Any): AppResult<Unit> {
                replacedController = proxyController
                return AppResult.Success(Unit)
            }
        }
        val listener = object : ActivityClientLifecycleListener {
            override fun onActivityResumed(token: IBinder) {
                resumedTokens += token
            }

            override fun onFinishActivity(token: IBinder) {
                finishedTokens += token
            }
        }
        val proxy = ActivityClientProxy(context, singletonAdapter = adapter, lifecycleListener = listener)

        assertInstanceOf(BinderHookResult.Installed::class.java, proxy.install())
        val controller = replacedController as FakeActivityClient
        controller.activityResumed(9, token, GUEST_PKG)
        assertTrue(controller.finishActivity(token, 1, GUEST_PKG))
        assertEquals(listOf(token), resumedTokens)
        assertEquals(listOf(token), finishedTokens)
    }

    @Test
    fun `PackageManagerProxy consults VirtualPackageDelegate before falling back to host package`() {
        val comp = mockk<ComponentName> {
            every { packageName } returns GUEST_PKG
            every { className } returns "com.example.guest.Main"
        }
        val intent = mockk<Intent>(relaxed = true)
        val target = object : FakePackageManager {
            override fun getPackageInfo(packageName: String, flags: Long): String = "sys:$packageName"
            override fun getActivityInfo(component: ComponentName, flags: Long): String = "sys:${component.packageName}"
            override fun resolveIntent(intent: Intent, resolvedType: String?): String = "sys:intent"
        }
        val delegate = object : VirtualPackageDelegate {
            override fun resolvePackageQuery(methodName: String, packageName: String, args: Array<Any?>): Any? =
                if (packageName == GUEST_PKG) "virtual:$packageName" else null

            override fun resolveComponentQuery(methodName: String, component: ComponentName, args: Array<Any?>): Any? =
                "virtual:${component.className}"
        }
        val proxy = PackageManagerProxy(context, virtualPackageDelegate = delegate)
        val pm = (proxy.createProxyForTarget(target) as AppResult.Success).data as FakePackageManager

        assertEquals("virtual:$GUEST_PKG", pm.getPackageInfo(GUEST_PKG, 0L))
        assertEquals("sys:android", pm.getPackageInfo("android", 0L))
        assertEquals("virtual:com.example.guest.Main", pm.getActivityInfo(comp, 0L))
        assertEquals("sys:intent", pm.resolveIntent(intent, null))
    }

    @Test
    fun `Permission AppOps Storage and ContentService proxies degrade SecurityException with diagnostics`() {
        val volume = mockk<StorageVolume>()
        val target = object : FakeSecurityServices {
            override fun checkPermission(perm: String, pkg: String, deviceId: Int): Int =
                throw SecurityException("perm denied")
            override fun checkOperation(op: Int, uid: Int, pkg: String): Int = throw SecurityException("op denied")
            override fun finishOperation(op: Int, uid: Int, pkg: String) = throw SecurityException("finish denied")
            override fun getVolumeList(uid: Int, pkg: String, flags: Int): Array<StorageVolume> = emptyArray()
            override fun mkdirs(pkg: String, path: String): Int = throw SecurityException("mkdirs denied")
            override fun registerContentObserver(pkg: String, notifyForDescendants: Boolean) =
                throw SecurityException("observer denied")
            override fun enqueueNotificationWithTag(pkg: String, tag: String?, id: Int): String = "notif:$pkg"
            override fun schedule(jobInfo: JobInfo, pkg: String): Int = throw SecurityException("job denied")
            override fun getUsers(excludeDying: Boolean): List<String> = throw SecurityException("users denied")
            override fun getApplicationRestrictions(pkg: String): String = "restrict:$pkg"
            override fun getActiveNetwork(pkg: String): Any? = throw SecurityException("net denied")
            override fun registerNetworkCallback(pkg: String): String = "netcb:$pkg"
        }

        val perm = (PermissionManagerProxy(context).createProxyForTarget(target) as AppResult.Success)
            .data as FakeSecurityServices
        val appOps = (AppOpsManagerProxy(context).createProxyForTarget(target) as AppResult.Success)
            .data as FakeSecurityServices
        val storage = (
            StorageManagerProxy(context, volumeDelegate = { arrayOf(volume) }).createProxyForTarget(target)
                as AppResult.Success
            ).data as FakeSecurityServices
        val content = (ContentServiceProxy(context).createProxyForTarget(target) as AppResult.Success)
            .data as FakeSecurityServices

        assertEquals(PackageManager.PERMISSION_DENIED, perm.checkPermission("CAMERA", GUEST_PKG, 0))
        assertEquals(AppOpsManager.MODE_ALLOWED, appOps.checkOperation(1, 1000, GUEST_PKG))
        appOps.finishOperation(1, 1000, GUEST_PKG)
        assertSame(volume, storage.getVolumeList(0, GUEST_PKG, 0).single())
        assertEquals(0, storage.mkdirs(GUEST_PKG, "/data"))
        content.registerContentObserver(GUEST_PKG, true)

        assertEquals(5, diagnostics.size)
        assertTrue(diagnostics.all { it.code == BinderErrorCodes.SECURITY_DEGRADED })
    }

    @Test
    fun `Notification JobScheduler User and Connectivity proxies rewrite packages and degrade safely`() {
        val rawJob = mockk<JobInfo>()
        val mappedJob = mockk<JobInfo>()
        var seenJob: JobInfo? = null
        val target = object : FakeSecurityServices {
            override fun checkPermission(perm: String, pkg: String, deviceId: Int): Int = 0
            override fun checkOperation(op: Int, uid: Int, pkg: String): Int = 0
            override fun finishOperation(op: Int, uid: Int, pkg: String) = Unit
            override fun getVolumeList(uid: Int, pkg: String, flags: Int): Array<StorageVolume> = emptyArray()
            override fun mkdirs(pkg: String, path: String): Int = 0
            override fun registerContentObserver(pkg: String, notifyForDescendants: Boolean) = Unit
            override fun enqueueNotificationWithTag(pkg: String, tag: String?, id: Int): String = "notif:$pkg"
            override fun schedule(jobInfo: JobInfo, pkg: String): Int {
                seenJob = jobInfo
                throw IllegalArgumentException("bad job")
            }
            override fun getUsers(excludeDying: Boolean): List<String> = throw SecurityException("no MANAGE_USERS")
            override fun getApplicationRestrictions(pkg: String): String = "restrict:$pkg"
            override fun getActiveNetwork(pkg: String): Any? = throw SecurityException("no ACCESS_NETWORK_STATE")
            override fun registerNetworkCallback(pkg: String): String = "netcb:$pkg"
        }

        val notif = (NotificationManagerProxy(context).createProxyForTarget(target) as AppResult.Success)
            .data as FakeSecurityServices
        val job = (
            JobSchedulerProxy(context, jobInfoDelegate = { mappedJob }).createProxyForTarget(target)
                as AppResult.Success
            ).data as FakeSecurityServices
        val user = (UserManagerProxy(context).createProxyForTarget(target) as AppResult.Success)
            .data as FakeSecurityServices
        val conn = (ConnectivityManagerProxy(context).createProxyForTarget(target) as AppResult.Success)
            .data as FakeSecurityServices

        assertEquals("notif:$HOST_PKG", notif.enqueueNotificationWithTag(GUEST_PKG, "t", 1))
        assertEquals(JobScheduler.RESULT_FAILURE, job.schedule(rawJob, GUEST_PKG))
        assertSame(mappedJob, seenJob)
        assertEquals(emptyList<String>(), user.getUsers(true))
        assertEquals("restrict:$HOST_PKG", user.getApplicationRestrictions(GUEST_PKG))
        assertNull(conn.getActiveNetwork(GUEST_PKG))
        assertEquals("netcb:$HOST_PKG", conn.registerNetworkCallback(GUEST_PKG))
        assertEquals(3, diagnostics.size)
    }

    @Test
    fun `WindowManagerProxy wraps openSession and rewrites LayoutParams packageName by type`() {
        val attrs = mockk<WindowManager.LayoutParams>(relaxed = true)
        attrs.packageName = GUEST_PKG
        val rawSession = object : FakeWindowSession {
            override fun addToDisplayAsUser(pkg: String, attrs: WindowManager.LayoutParams): String =
                "$pkg:${attrs.packageName}"
        }
        val rawWm = object : FakeWindowManager {
            override fun openSession(pkg: String): FakeWindowSession = rawSession
        }

        val wm = (WindowManagerProxy(context).createProxyForTarget(rawWm) as AppResult.Success)
            .data as FakeWindowManager
        val session = wm.openSession(GUEST_PKG)

        assertNotSame(rawSession, session)
        assertEquals("$HOST_PKG:$HOST_PKG", session.addToDisplayAsUser(GUEST_PKG, attrs))
        assertEquals(HOST_PKG, attrs.packageName)
    }

    @Test
    fun `ContentProviderProxy isolates concurrent providers and degrades SecurityException`() {
        val binderA = mockk<IBinder>()
        val binderB = mockk<IBinder>()
        val providerA = object : FakeProvider {
            override fun asBinder(): IBinder = binderA
            override fun query(pkg: String, selection: String): String = "A:$pkg"
            override fun call(pkg: String, method: String): String = throw SecurityException("uid mismatch")
        }
        val providerB = object : FakeProvider {
            override fun asBinder(): IBinder = binderB
            override fun query(pkg: String, selection: String): String = "B:$pkg"
            override fun call(pkg: String, method: String): String = "B-call:$pkg"
        }

        val cpProxy = ContentProviderProxy(context)
        assertInstanceOf(BinderHookResult.Installed::class.java, cpProxy.install())
        val wrappedA = (cpProxy.wrap(providerA) as AppResult.Success).data as FakeProvider
        val wrappedB = (cpProxy.wrap(providerB) as AppResult.Success).data as FakeProvider

        assertEquals("A:$HOST_PKG", wrappedA.query(GUEST_PKG, "x"))
        assertEquals("B:$HOST_PKG", wrappedB.query(GUEST_PKG, "x"))
        assertNull(wrappedA.call(GUEST_PKG, "ping"))
        assertEquals("B-call:$HOST_PKG", wrappedB.call(GUEST_PKG, "ping"))
        assertEquals(1, diagnostics.size)
        assertEquals(BinderErrorCodes.SECURITY_DEGRADED, diagnostics.single().code)
    }

    companion object {
        private const val HOST_PKG = "com.modlab.sandbox"
        private const val GUEST_PKG = "com.example.guest"
    }
}
