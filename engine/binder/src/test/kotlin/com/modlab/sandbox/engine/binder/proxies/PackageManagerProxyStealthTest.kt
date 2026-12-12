package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderContext
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PackageManagerProxyStealthTest {
    private val context = BinderContext(
        hostPackageName = HOST_PKG,
        guestPackageName = GUEST_PKG,
        userId = 0,
        hostUid = HOST_UID,
    )

    private class FakeParceledListSlice(private val mList: List<*>) {
        fun getList(): List<*> = mList
    }

    private class FieldOnlyParceledListSlice(@JvmField var mList: List<*>)

    private interface FakeStealthPackageManager {
        fun getPackageInfo(packageName: String, flags: Long, userId: Int): PackageInfo?

        fun getPackageInfoVersioned(versionedFlags: Any?, packageName: String, userId: Int): PackageInfo?

        fun getApplicationInfo(packageName: String, flags: Long, userId: Int): ApplicationInfo?

        fun getInstallSourceInfo(packageName: String, userId: Int): Any?

        fun getPackagesForUid(uid: Int): Array<String>?

        fun hasSigningCertificate(packageName: String, certificate: ByteArray, type: Int): Boolean

        fun getInstalledPackages(flags: Long, userId: Int): Any?

        fun getInstalledApplications(flags: Long, userId: Int): Any?

        fun queryIntentActivities(intent: Intent, resolvedType: String?, flags: Long, userId: Int): Any?

        fun queryIntentServices(intent: Intent, resolvedType: String?, flags: Long, userId: Int): Any?

        fun queryIntentReceivers(intent: Intent, resolvedType: String?, flags: Long, userId: Int): Any?

        fun queryIntentContentProviders(intent: Intent, resolvedType: String?, flags: Long, userId: Int): Any?
    }

    @Test
    fun `isHiddenPackage hides host and xposed packages on package metadata queries`() {
        val forwardedPackages = mutableListOf<String>()
        val target = mockk<FakeStealthPackageManager>(relaxed = true)
        every { target.getPackageInfo(any(), any(), any()) } answers {
            val pkg = firstArg<String>()
            forwardedPackages += pkg
            packageInfo(pkg)
        }
        every { target.getPackageInfoVersioned(any(), any(), any()) } answers {
            val pkg = secondArg<String>()
            forwardedPackages += pkg
            packageInfo(pkg)
        }
        every { target.getApplicationInfo(any(), any(), any()) } answers {
            val pkg = firstArg<String>()
            forwardedPackages += pkg
            applicationInfo(pkg)
        }

        val delegate = object : VirtualPackageDelegate {
            override fun isHiddenPackage(packageName: String): Boolean =
                packageName == HOST_PKG || packageName == XPOSED_MOD_PKG

            override fun resolvePackageQuery(methodName: String, packageName: String, args: Array<Any?>): Any? =
                if (packageName == GUEST_PKG) packageInfo(GUEST_PKG) else null
        }
        val pm = createProxy(target, delegate)

        assertNull(pm.getPackageInfo(HOST_PKG, 0L, 0))
        assertNull(pm.getPackageInfoVersioned(Any(), XPOSED_MOD_PKG, 0))
        assertNull(pm.getApplicationInfo(HOST_PKG, 0L, 0))
        assertEquals(GUEST_PKG, pm.getPackageInfo(GUEST_PKG, 0L, 0)?.packageName)
        assertEquals("android", pm.getPackageInfo("android", 0L, 0)?.packageName)
        assertEquals(listOf("android"), forwardedPackages)
    }

    @Test
    fun `hasSigningCertificate delegates by argument type and falls back when delegate returns null`() {
        val expectedCert = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val target = mockk<FakeStealthPackageManager>(relaxed = true)
        every { target.hasSigningCertificate("com.other.app", any(), 1) } returns true

        val delegate = object : VirtualPackageDelegate {
            override fun isHiddenPackage(packageName: String): Boolean = packageName == HOST_PKG

            override fun resolveHasSigningCertificate(
                packageName: String,
                certificate: ByteArray,
                type: Int,
            ): Boolean? = if (packageName == GUEST_PKG) {
                certificate.contentEquals(expectedCert) && type == 1
            } else {
                null
            }
        }
        val pm = createProxy(target, delegate)

        assertTrue(pm.hasSigningCertificate(GUEST_PKG, expectedCert, 1))
        assertFalse(pm.hasSigningCertificate(GUEST_PKG, byteArrayOf(0x09), 1))
        assertFalse(pm.hasSigningCertificate(HOST_PKG, expectedCert, 1))
        assertTrue(pm.hasSigningCertificate("com.other.app", expectedCert, 1))
        verify(exactly = 0) { target.hasSigningCertificate(GUEST_PKG, any(), any()) }
        verify(exactly = 0) { target.hasSigningCertificate(HOST_PKG, any(), any()) }
        verify(exactly = 1) { target.hasSigningCertificate("com.other.app", expectedCert, 1) }
    }

    @Test
    fun `getInstallSourceInfo and getPackagesForUid consult delegate before system fallback`() {
        val target = mockk<FakeStealthPackageManager>(relaxed = true)
        every { target.getInstallSourceInfo("com.system.app", 0) } returns "sys-installer"
        every { target.getPackagesForUid(99999) } returns arrayOf("com.system.other")

        val delegate = object : VirtualPackageDelegate {
            override fun isHiddenPackage(packageName: String): Boolean = packageName == XPOSED_MOD_PKG

            override fun resolveInstallSourceInfo(packageName: String): Any? =
                if (packageName == GUEST_PKG) "spoofed-vending-source" else null

            override fun resolvePackagesForUid(uid: Int): Array<String>? =
                if (uid == HOST_UID) arrayOf(GUEST_PKG) else null
        }
        val pm = createProxy(target, delegate)

        assertEquals("spoofed-vending-source", pm.getInstallSourceInfo(GUEST_PKG, 0))
        assertNull(pm.getInstallSourceInfo(XPOSED_MOD_PKG, 0))
        assertEquals("sys-installer", pm.getInstallSourceInfo("com.system.app", 0))
        assertArrayEquals(arrayOf(GUEST_PKG), pm.getPackagesForUid(HOST_UID))
        assertArrayEquals(arrayOf("com.system.other"), pm.getPackagesForUid(99999))
        verify(exactly = 0) { target.getInstallSourceInfo(GUEST_PKG, any()) }
        verify(exactly = 0) { target.getPackagesForUid(HOST_UID) }
    }

    @Test
    fun `getInstalledPackages and getInstalledApplications filter List and ParceledListSlice results`() {
        val pkgSlice = FakeParceledListSlice(
            listOf(packageInfo(GUEST_PKG), packageInfo(HOST_PKG), packageInfo(XPOSED_MOD_PKG)),
        )
        val appFieldSlice = FieldOnlyParceledListSlice(
            listOf(applicationInfo(GUEST_PKG), applicationInfo(HOST_PKG)),
        )
        val observedMethods = mutableListOf<String>()
        val target = mockk<FakeStealthPackageManager>(relaxed = true)
        every { target.getInstalledPackages(0L, 0) } returns pkgSlice
        every { target.getInstalledApplications(0L, 0) } returns appFieldSlice

        val delegate = object : VirtualPackageDelegate {
            override fun isHiddenPackage(packageName: String): Boolean =
                packageName == HOST_PKG || packageName == XPOSED_MOD_PKG

            override fun filterInstalledResult(methodName: String, result: Any?): Any? {
                observedMethods += methodName
                return result
            }
        }
        val pm = createProxy(target, delegate)

        val filteredPkgSlice = pm.getInstalledPackages(0L, 0) as FakeParceledListSlice
        val filteredAppSlice = pm.getInstalledApplications(0L, 0) as FieldOnlyParceledListSlice

        assertEquals(listOf(GUEST_PKG), filteredPkgSlice.getList().map { (it as PackageInfo).packageName })
        assertEquals(listOf(GUEST_PKG), filteredAppSlice.mList.map { (it as ApplicationInfo).packageName })
        assertEquals(listOf("getInstalledPackages", "getInstalledApplications"), observedMethods)
    }

    @Test
    fun `queryIntent methods pass system results through filterInstalledResult and strip hidden packages`() {
        val intent = mockk<Intent>(relaxed = true)
        val target = mockk<FakeStealthPackageManager>(relaxed = true)
        every { target.queryIntentActivities(any(), any(), any(), any()) } returns FakeParceledListSlice(
            listOf(resolveActivity(GUEST_PKG), resolveActivity(HOST_PKG)),
        )
        every { target.queryIntentServices(any(), any(), any(), any()) } returns listOf(
            resolveService(GUEST_PKG),
            resolveService(XPOSED_MOD_PKG),
        )
        every { target.queryIntentReceivers(any(), any(), any(), any()) } returns listOf(
            resolveActivity(HOST_PKG),
        )
        every { target.queryIntentContentProviders(any(), any(), any(), any()) } returns listOf(
            resolveProvider(GUEST_PKG),
            resolveProvider(XPOSED_MOD_PKG),
        )

        val filteredCalls = mutableListOf<String>()
        val delegate = object : VirtualPackageDelegate {
            override fun isHiddenPackage(packageName: String): Boolean =
                packageName == HOST_PKG || packageName == XPOSED_MOD_PKG

            override fun filterInstalledResult(methodName: String, result: Any?): Any? {
                filteredCalls += methodName
                return result
            }
        }
        val pm = createProxy(target, delegate)

        val activities = (pm.queryIntentActivities(intent, null, 0L, 0) as FakeParceledListSlice).getList()

        @Suppress("UNCHECKED_CAST")
        val services = pm.queryIntentServices(intent, null, 0L, 0) as List<ResolveInfo>

        @Suppress("UNCHECKED_CAST")
        val receivers = pm.queryIntentReceivers(intent, null, 0L, 0) as List<ResolveInfo>

        @Suppress("UNCHECKED_CAST")
        val providers = pm.queryIntentContentProviders(intent, null, 0L, 0) as List<ResolveInfo>

        assertEquals(listOf(GUEST_PKG), activities.map { (it as ResolveInfo).activityInfo.packageName })
        assertEquals(listOf(GUEST_PKG), services.map { it.serviceInfo.packageName })
        assertTrue(receivers.isEmpty())
        assertEquals(listOf(GUEST_PKG), providers.map { it.providerInfo.packageName })
        assertEquals(
            listOf(
                "queryIntentActivities",
                "queryIntentServices",
                "queryIntentReceivers",
                "queryIntentContentProviders",
            ),
            filteredCalls,
        )
    }

    private fun createProxy(
        target: FakeStealthPackageManager,
        delegate: VirtualPackageDelegate,
    ): FakeStealthPackageManager {
        val proxy = PackageManagerProxy(context, virtualPackageDelegate = delegate)
        return (proxy.createProxyForTarget(target) as AppResult.Success).data as FakeStealthPackageManager
    }

    private fun packageInfo(pkg: String): PackageInfo = PackageInfo().apply { packageName = pkg }

    private fun applicationInfo(pkg: String): ApplicationInfo = ApplicationInfo().apply { packageName = pkg }

    private fun resolveActivity(pkg: String): ResolveInfo = ResolveInfo().apply {
        activityInfo = ActivityInfo().apply { packageName = pkg }
    }

    private fun resolveService(pkg: String): ResolveInfo = ResolveInfo().apply {
        serviceInfo = ServiceInfo().apply { packageName = pkg }
    }

    private fun resolveProvider(pkg: String): ResolveInfo = ResolveInfo().apply {
        providerInfo = ProviderInfo().apply { packageName = pkg }
    }

    companion object {
        private const val HOST_PKG = "com.modlab.sandbox"
        private const val GUEST_PKG = "com.example.guest"
        private const val XPOSED_MOD_PKG = "com.example.xposed.mod"
        private const val HOST_UID = 10245
    }
}
