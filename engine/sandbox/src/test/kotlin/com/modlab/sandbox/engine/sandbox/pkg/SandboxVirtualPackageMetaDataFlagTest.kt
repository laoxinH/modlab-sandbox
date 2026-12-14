package com.modlab.sandbox.engine.sandbox.pkg

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.bootstrap.ActivityThreadBindingAdapter
import com.modlab.sandbox.engine.sandbox.bootstrap.ActivityThreadStateBinder
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultGuestEnvironmentBuilder
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapRequest
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestEnvironment
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestFrameworkBridge
import com.modlab.sandbox.engine.sandbox.ipc.toDomain
import com.modlab.sandbox.engine.sandbox.ipc.toDto
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.IdentityHashMap

class SandboxVirtualPackageMetaDataFlagTest {
    @Test
    fun `getApplicationInfo respects PackageManager GET_META_DATA flag`() = runTest {
        val bundles = IdentityBundleRecorder()
        val record = nativeMetaRecord()
        val delegate = createDelegateWithRecord(record, bundles)

        val withoutFlags = delegate.resolvePackageQuery(
            "getApplicationInfo",
            record.packageName,
            arrayOf(record.packageName, 0L, 0),
        ) as ApplicationInfo
        assertNull(withoutFlags.metaData)

        val withHighUserId = delegate.resolvePackageQuery(
            "getApplicationInfo",
            record.packageName,
            arrayOf(record.packageName, 0L, PackageManager.GET_META_DATA),
        ) as ApplicationInfo
        assertNull(withHighUserId.metaData)

        val withLongFlag = delegate.resolvePackageQuery(
            "getApplicationInfo",
            record.packageName,
            arrayOf(record.packageName, PackageManager.GET_META_DATA.toLong(), 0),
        ) as ApplicationInfo
        assertEquals("normal", bundles.valuesFor(requireNotNull(withLongFlag.metaData))["flavor"])

        val withIntFlag = delegate.resolvePackageQuery(
            "getApplicationInfo",
            record.packageName,
            arrayOf(record.packageName, PackageManager.GET_META_DATA, 0),
        ) as ApplicationInfo
        assertEquals("normal", bundles.valuesFor(requireNotNull(withIntFlag.metaData))["flavor"])
    }

    @Test
    fun `getPackageInfo respects PackageManager GET_META_DATA flag`() = runTest {
        val bundles = IdentityBundleRecorder()
        val record = nativeMetaRecord()
        val delegate = createDelegateWithRecord(record, bundles)

        mockkConstructor(PackageInfo::class)
        try {
            every { anyConstructed<PackageInfo>().longVersionCode = any() } just Runs

            val withoutFlags = delegate.resolvePackageQuery(
                "getPackageInfo",
                record.packageName,
                arrayOf(record.packageName, 0L, 0),
            ) as PackageInfo
            assertNull(withoutFlags.applicationInfo?.metaData)
            assertNull(withoutFlags.activities?.firstOrNull()?.metaData)

            val withFlag = delegate.resolvePackageQuery(
                "getPackageInfo",
                record.packageName,
                arrayOf(record.packageName, PackageManager.GET_META_DATA.toLong(), 0),
            ) as PackageInfo
            val appMeta = requireNotNull(withFlag.applicationInfo?.metaData)
            val actMeta = requireNotNull(withFlag.activities?.firstOrNull()?.metaData)
            assertEquals("normal", bundles.valuesFor(appMeta)["flavor"])
            assertEquals("demo_native", bundles.valuesFor(actMeta)["android.app.lib_name"])
        } finally {
            unmockkConstructor(PackageInfo::class)
        }
    }

    @Test
    fun `getPackageInfo populates requestedPermissions and flags with GET_PERMISSIONS and survives IPC`() = runTest {
        val bundles = IdentityBundleRecorder()
        val permissions = listOf(
            "android.permission.INTERNET",
            "android.permission.READ_EXTERNAL_STORAGE",
        )
        val roundTripped = nativeMetaRecord().copy(requestedPermissions = permissions).toDto().toDomain()
        assertEquals(permissions, roundTripped.requestedPermissions)

        val store = VirtualPackageStore().apply { put(roundTripped) }
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout("/data/user/0/com.modlab.sandbox/files/modlab_sandbox"),
            hostUid = 10421,
            bundleFactory = bundles::createBundle,
            permissionGrantedChecker = { perm -> perm == "android.permission.INTERNET" },
        )

        mockkConstructor(PackageInfo::class)
        try {
            every { anyConstructed<PackageInfo>().longVersionCode = any() } just Runs

            val withoutFlag = delegate.resolvePackageQuery(
                "getPackageInfo",
                roundTripped.packageName,
                arrayOf(roundTripped.packageName, 0L, 0),
            ) as PackageInfo
            assertNull(withoutFlag.requestedPermissions)
            assertNull(withoutFlag.requestedPermissionsFlags)

            val withFlag = delegate.resolvePackageQuery(
                "getPackageInfo",
                roundTripped.packageName,
                arrayOf(roundTripped.packageName, PackageManager.GET_PERMISSIONS.toLong(), 0),
            ) as PackageInfo
            assertEquals(permissions, requireNotNull(withFlag.requestedPermissions).toList())
            assertEquals(
                listOf(PackageInfo.REQUESTED_PERMISSION_GRANTED, 0),
                requireNotNull(withFlag.requestedPermissionsFlags).toList(),
            )
        } finally {
            unmockkConstructor(PackageInfo::class)
        }
    }

    @Test
    fun `getActivityInfo populates NativeActivity lib_name metadata only with GET_META_DATA`() = runTest {
        val bundles = IdentityBundleRecorder()
        val record = nativeMetaRecord()
        val delegate = createDelegateWithRecord(record, bundles)
        val activityComp = componentMock(record.packageName, "android.app.NativeActivity")

        val withFlag = delegate.resolveComponentQuery(
            "getActivityInfo",
            activityComp,
            arrayOf(activityComp, PackageManager.GET_META_DATA.toLong(), 0),
        ) as ActivityInfo
        assertNotNull(withFlag.metaData)
        assertEquals("demo_native", bundles.valuesFor(requireNotNull(withFlag.metaData))["android.app.lib_name"])
        assertEquals("normal", bundles.valuesFor(requireNotNull(withFlag.applicationInfo?.metaData))["flavor"])

        val withoutFlag = delegate.resolveComponentQuery(
            "getActivityInfo",
            activityComp,
            arrayOf(activityComp, 0L, 0),
        ) as ActivityInfo
        assertNull(withoutFlag.metaData)
        assertNull(withoutFlag.applicationInfo?.metaData)
    }

    @Test
    fun `getServiceInfo and getProviderInfo respect GET_META_DATA flag`() = runTest {
        val bundles = IdentityBundleRecorder()
        val record = nativeMetaRecord()
        val delegate = createDelegateWithRecord(record, bundles)
        val serviceComp = componentMock(record.packageName, "${record.packageName}.WorkerService")
        val providerComp = componentMock(record.packageName, "${record.packageName}.InitProvider")

        val serviceWithFlag = delegate.resolveComponentQuery(
            "getServiceInfo",
            serviceComp,
            arrayOf(serviceComp, PackageManager.GET_META_DATA.toLong(), 0),
        ) as ServiceInfo
        assertEquals("worker", bundles.valuesFor(requireNotNull(serviceWithFlag.metaData))["service.role"])
        val serviceWithoutFlag = delegate.resolveComponentQuery(
            "getServiceInfo",
            serviceComp,
            arrayOf(serviceComp, 0L, 0),
        ) as ServiceInfo
        assertNull(serviceWithoutFlag.metaData)

        val providerWithFlag = delegate.resolveComponentQuery(
            "getProviderInfo",
            providerComp,
            arrayOf(providerComp, PackageManager.GET_META_DATA.toLong(), 0),
        ) as ProviderInfo
        assertEquals("androidx.startup", bundles.valuesFor(requireNotNull(providerWithFlag.metaData))["init.key"])
        val providerWithoutFlag = delegate.resolveComponentQuery(
            "getProviderInfo",
            providerComp,
            arrayOf(providerComp, 0L, 0),
        ) as ProviderInfo
        assertNull(providerWithoutFlag.metaData)
    }

    @Test
    fun `DefaultGuestEnvironmentBuilder installs ApplicationInfo with null metaData into LoadedApk`() {
        val store = VirtualPackageStore()
        val capture = CapturingFrameworkBridge()
        val bindingAdapter = CapturingBindingAdapter()
        val hostContext = mockk<Context>(relaxed = true) {
            every { packageName } returns "com.modlab.sandbox"
            every { classLoader } returns javaClass.classLoader
        }
        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            frameworkBridge = capture,
            stateBinder = ActivityThreadStateBinder(bindingAdapter),
        )
        val result = builder.buildEnvironment(
            GuestBootstrapRequest(
                hostPackageName = "com.modlab.sandbox",
                packageRecord = nativeMetaRecord(),
                slotIndex = 0,
                sandboxRoot = "/tmp/modlab",
            ),
        )

        val env = assertInstanceOf(AppResult.Success::class.java, result).data as GuestEnvironment
        assertNull(env.applicationInfo.metaData)
        assertNull(requireNotNull(capture.loadedApkAppInfo).metaData)
        assertNull(requireNotNull(bindingAdapter.boundAppInfo).metaData)
    }

    private suspend fun createDelegateWithRecord(
        record: VirtualPackageRecord,
        bundles: IdentityBundleRecorder,
    ): SandboxVirtualPackageDelegate {
        val store = VirtualPackageStore()
        store.put(record)
        return SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout("/data/user/0/com.modlab.sandbox/files/modlab_sandbox"),
            hostUid = 10421,
            bundleFactory = bundles::createBundle,
        )
    }

    private fun componentMock(pkg: String, cls: String): ComponentName = mockk {
        every { packageName } returns pkg
        every { className } returns cls
    }

    private fun nativeMetaRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.nativetest",
        label = "Native Test",
        versionName = "1.0.0",
        versionCode = 1L,
        baseApkPath = "/sandbox/base.apk",
        nativeLibDir = "/sandbox/lib/arm64",
        metaData = listOf(VirtualMetaEntry("flavor", VirtualMetaEntry.TYPE_STRING, "normal")),
        components = listOf(
            VirtualComponentRecord(
                packageName = "com.example.nativetest",
                className = "android.app.NativeActivity",
                kind = VirtualComponentKind.ACTIVITY,
                exported = true,
                metaData = listOf(
                    VirtualMetaEntry("android.app.lib_name", VirtualMetaEntry.TYPE_STRING, "demo_native"),
                ),
            ),
            VirtualComponentRecord(
                packageName = "com.example.nativetest",
                className = "com.example.nativetest.WorkerService",
                kind = VirtualComponentKind.SERVICE,
                metaData = listOf(VirtualMetaEntry("service.role", VirtualMetaEntry.TYPE_STRING, "worker")),
            ),
            VirtualComponentRecord(
                packageName = "com.example.nativetest",
                className = "com.example.nativetest.InitProvider",
                kind = VirtualComponentKind.PROVIDER,
                authorities = listOf("com.example.nativetest.startup"),
                metaData = listOf(VirtualMetaEntry("init.key", VirtualMetaEntry.TYPE_STRING, "androidx.startup")),
            ),
        ),
    )

    private class CapturingFrameworkBridge : GuestFrameworkBridge {
        var loadedApkAppInfo: ApplicationInfo? = null

        override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader = parent

        override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> {
            loadedApkAppInfo = applicationInfo
            return AppResult.Success(Any())
        }

        override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
            AppResult.Success(hostContext)
    }

    private class CapturingBindingAdapter : ActivityThreadBindingAdapter {
        var boundAppInfo: ApplicationInfo? = null

        override fun registerLoadedApkInPackages(packageName: String, loadedApk: Any) = AppResult.Success(Unit)

        override fun updateLoadedApkFields(
            loadedApk: Any,
            applicationInfo: ApplicationInfo,
            classLoader: ClassLoader,
        ) = AppResult.Success(Unit)

        override fun updateBoundApplication(
            loadedApk: Any,
            applicationInfo: ApplicationInfo,
            processName: String,
        ): AppResult<Unit> {
            boundAppInfo = applicationInfo
            return AppResult.Success(Unit)
        }

        override fun bindLoadedApkApplication(loadedApk: Any, application: Application) = AppResult.Success(Unit)

        override fun bindActivityThreadApplication(application: Application) = AppResult.Success(Unit)

        override fun bindOuterContext(guestContext: Context, application: Application) = AppResult.Success(Unit)
    }

    private class IdentityBundleRecorder {
        private val entries = IdentityHashMap<Bundle, MutableMap<String, Any?>>()

        fun createBundle(): Bundle {
            val backing = mutableMapOf<String, Any?>()
            val bundle = mockk<Bundle>(relaxed = true) {
                every { putString(any(), any()) } answers { backing[firstArg()] = secondArg<String?>() }
                every { putInt(any(), any()) } answers { backing[firstArg()] = secondArg<Int>() }
                every { putBoolean(any(), any()) } answers { backing[firstArg()] = secondArg<Boolean>() }
                every { putFloat(any(), any()) } answers { backing[firstArg()] = secondArg<Float>() }
                every { putLong(any(), any()) } answers { backing[firstArg()] = secondArg<Long>() }
            }
            entries[bundle] = backing
            return bundle
        }

        fun valuesFor(bundle: Bundle): Map<String, Any?> = entries[bundle].orEmpty()
    }
}
