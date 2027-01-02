package com.modlab.sandbox.engine.sandbox.runtime

import android.app.Application
import android.content.ContentProvider
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestApplicationSession
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapReport
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapStep
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestEnvironment
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.DecodedAndroidStubUri
import com.modlab.sandbox.engine.sandbox.process.GuestPrewarmContract
import com.modlab.sandbox.engine.sandbox.process.StubProviderUriCodec
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class VirtualContentProviderExternalAccessTest {
    @AfterEach
    fun tearDown() {
        unmockkObject(StubProviderUriCodec)
    }

    @Test
    fun `external UID is denied call including internal prewarm method`() = runTest {
        val dispatcher = createDispatcher(
            callingUid = 10999,
            myUid = 10426,
            providerMap = emptyMap(),
        )

        assertThrows(SecurityException::class.java) {
            dispatcher.call(0, "", GuestPrewarmContract.METHOD_PREWARM_GUEST, null, null)
        }
        assertThrows(SecurityException::class.java) {
            dispatcher.call(0, "com.guest.app.private", "secret", null, null)
        }
    }

    @Test
    fun `external UID can open grantable provider via encoded stub URI but is blocked on private provider`() = runTest {
        val encodedGrantUri = mockk<Uri>(relaxed = true)
        val decodedGrantUri = mockk<Uri>(relaxed = true)
        val encodedPrivateUri = mockk<Uri>(relaxed = true)
        val decodedPrivateUri = mockk<Uri>(relaxed = true)
        val expectedPfd = mockk<ParcelFileDescriptor>(relaxed = true)
        val fileProvider = mockk<ContentProvider>(relaxed = true) {
            every { openFile(decodedGrantUri, "r") } returns expectedPfd
        }
        val privateProvider = mockk<ContentProvider>(relaxed = true)

        mockkObject(StubProviderUriCodec)
        every { StubProviderUriCodec.decodeStubUri(encodedGrantUri) } returns DecodedAndroidStubUri(
            guestAuthority = "com.guest.app.fileprovider",
            guestUri = decodedGrantUri,
            stubSlotIndex = 0,
        )
        every { StubProviderUriCodec.decodeStubUri(encodedPrivateUri) } returns DecodedAndroidStubUri(
            guestAuthority = "com.guest.app.private",
            guestUri = decodedPrivateUri,
            stubSlotIndex = 0,
        )

        val dispatcher = createDispatcher(
            callingUid = 10999,
            myUid = 10426,
            providerMap = mapOf(
                "com.guest.app.fileprovider" to fileProvider,
                "com.guest.app.private" to privateProvider,
            ),
        )

        assertSame(expectedPfd, dispatcher.openFile(0, encodedGrantUri, "r", null))
        verify(exactly = 1) { fileProvider.openFile(decodedGrantUri, "r") }

        assertThrows(SecurityException::class.java) {
            dispatcher.openFile(0, encodedPrivateUri, "r", null)
        }
        verify(exactly = 0) { privateProvider.openFile(any(), any()) }
    }

    @Test
    fun `external UID is denied bare non-encoded provider URI`() = runTest {
        val bareUri = mockk<Uri>(relaxed = true) {
            every { authority } returns "com.guest.app.fileprovider"
        }
        mockkObject(StubProviderUriCodec)
        every { StubProviderUriCodec.decodeStubUri(bareUri) } returns null

        val dispatcher = createDispatcher(
            callingUid = 10999,
            myUid = 10426,
            providerMap = emptyMap(),
        )

        assertThrows(SecurityException::class.java) {
            dispatcher.getType(0, bareUri)
        }
    }

    @Test
    fun `external UID is denied applyBatch without forwarding to guest provider`() = runTest {
        val fileProvider = mockk<ContentProvider>(relaxed = true)
        val dispatcher = createDispatcher(
            callingUid = 10999,
            myUid = 10426,
            providerMap = mapOf("com.guest.app.fileprovider" to fileProvider),
        )

        assertThrows(SecurityException::class.java) {
            dispatcher.applyBatch(0, "com.guest.app.fileprovider", arrayListOf())
        }
        verify(exactly = 0) { fileProvider.applyBatch(any(), any()) }
    }

    private fun buildPackageRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.guest.app",
        label = "Guest",
        versionName = "1.0",
        versionCode = 1L,
        baseApkPath = "/tmp/base.apk",
        nativeLibDir = "/tmp/lib",
        components = listOf(
            VirtualComponentRecord(
                packageName = "com.guest.app",
                className = "androidx.core.content.FileProvider",
                kind = VirtualComponentKind.PROVIDER,
                authorities = listOf("com.guest.app.fileprovider"),
                exported = false,
                grantUriPermissions = true,
            ),
            VirtualComponentRecord(
                packageName = "com.guest.app",
                className = "com.guest.app.PrivateProvider",
                kind = VirtualComponentKind.PROVIDER,
                authorities = listOf("com.guest.app.private"),
                exported = false,
                grantUriPermissions = false,
            ),
        ),
    )

    private suspend fun createDispatcher(
        callingUid: Int,
        myUid: Int,
        providerMap: Map<String, ContentProvider>,
    ): VirtualContentProviderDispatcher {
        val pkg = buildPackageRecord()
        val store = VirtualPackageStore().apply { put(pkg) }
        val report = GuestBootstrapReport(
            packageName = pkg.packageName,
            userId = VirtualApp.DEFAULT_USER_ID,
            slotIndex = 0,
            sandboxRoot = "/tmp/modlab",
            completedSteps = GuestBootstrapStep.entries,
            nativeIoStatus = NativeIoStatus(true, true, true, "LSPLT", 33, 5),
            binderReport = BinderInstallReport(emptyMap(), BinderHealthSnapshot(1, 1, 0, 0, 0, 0, emptyList())),
            xposedReport = ModuleLoadReport(emptyList(), emptyList(), lazySkipped = true),
            environment = GuestEnvironment(
                packageRecord = pkg,
                applicationInfo = ApplicationInfo().apply { packageName = pkg.packageName },
                classLoader = ClassLoader.getSystemClassLoader(),
                loadedApk = null,
                guestContext = mockk<Context>(relaxed = true),
            ),
            applicationSession = GuestApplicationSession(mockk<Application>(relaxed = true), 1),
        )
        return VirtualContentProviderDispatcher(
            componentResolver = VirtualComponentResolver(store),
            ensureBootstrappedForProvider = { AppResult.Success(report) },
            providerLookup = object : GuestProviderLookup {
                override fun findInstalledProvider(authority: String): ContentProvider? = providerMap[authority]

                override fun instantiateAndAttach(
                    authority: String,
                    component: VirtualComponentRecord,
                    report: GuestBootstrapReport,
                ): ContentProvider? = null
            },
            externalAccessGuard = ExternalProviderAccessGuard(
                callingUidProvider = { callingUid },
                myUidProvider = { myUid },
            ),
        )
    }
}
