package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.engine.sandbox.ipc.toDomain
import com.modlab.sandbox.engine.sandbox.ipc.toDto
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SandboxVirtualPackageMetadataTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `delegate preserves application theme flags uid and activity theme metadata`() {
        val store = VirtualPackageStore()
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout("/data/user/0/com.modlab.sandbox/files/modlab_sandbox"),
            hostUid = 10421,
        )
        val record = keyAttestationRecord()
        val activity = record.components.first { it.kind == VirtualComponentKind.ACTIVITY }
        val provider = record.components.first { it.kind == VirtualComponentKind.PROVIDER }

        val appInfo = delegate.toApplicationInfo(record)
        assertEquals(0x7f130009, appInfo.theme)
        assertEquals(0x00400004, appInfo.flags)
        assertEquals(10421, appInfo.uid)
        assertEquals(26, appInfo.minSdkVersion)

        val activityInfo = delegate.toActivityInfo(activity, appInfo)
        assertEquals(0x7f130101, activityInfo.theme)
        assertEquals(0x20, activityInfo.flags)
        assertEquals(2, activityInfo.launchMode)
        assertEquals(0x0480, activityInfo.configChanges)
        assertEquals(0x10, activityInfo.softInputMode)
        assertEquals(1, activityInfo.screenOrientation)
        assertEquals("io.github.vvb2060.keyattestation", activityInfo.taskAffinity)
        assertEquals(appInfo, activityInfo.applicationInfo)

        val providerInfo = delegate.toProviderInfo(provider, appInfo)
        assertTrue(providerInfo.grantUriPermissions)
        assertEquals(100, providerInfo.initOrder)
        assertTrue(providerInfo.multiprocess)
    }

    @Test
    fun `activity without an explicit theme inherits the application theme`() {
        val store = VirtualPackageStore()
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout("/data/user/0/com.modlab.sandbox/files/modlab_sandbox"),
            hostUid = 10421,
        )
        val record = keyAttestationRecord()
        val activity = record.components
            .first { it.kind == VirtualComponentKind.ACTIVITY }
            .copy(theme = 0)
        val appInfo = delegate.toApplicationInfo(record)

        val activityInfo = delegate.toActivityInfo(activity, appInfo)

        assertEquals(appInfo.theme, activityInfo.theme)
    }

    private fun keyAttestationRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "io.github.vvb2060.keyattestation",
        label = "Key Attestation",
        versionName = "1.8.3",
        versionCode = 183L,
        baseApkPath = "/sandbox/base.apk",
        nativeLibDir = "/sandbox/lib/arm64",
        targetSdkVersion = 35,
        minSdkVersion = 26,
        theme = 0x7f130009,
        flags = 0x00400004,
        icon = 0x7f0e0000,
        labelRes = 0x7f120001,
        components = listOf(
            VirtualComponentRecord(
                packageName = "io.github.vvb2060.keyattestation",
                className = "io.github.vvb2060.keyattestation.home.HomeActivity",
                kind = VirtualComponentKind.ACTIVITY,
                exported = true,
                theme = 0x7f130101,
                flags = 0x20,
                launchMode = 2,
                configChanges = 0x0480,
                softInputMode = 0x10,
                screenOrientation = 1,
                taskAffinity = "io.github.vvb2060.keyattestation",
                icon = 0x7f0e0001,
                labelRes = 0x7f120002,
            ),
            VirtualComponentRecord(
                packageName = "io.github.vvb2060.keyattestation",
                className = "androidx.startup.InitializationProvider",
                kind = VirtualComponentKind.PROVIDER,
                authorities = listOf("io.github.vvb2060.keyattestation.androidx-startup"),
                grantUriPermissions = true,
                initOrder = 100,
                multiprocess = true,
            ),
        ),
    )

    @Test
    fun `ipc dto round-trip preserves themes flags and typed metadata entries`() {
        val original = VirtualPackageRecord(
            packageName = "com.example.appcompat",
            label = "AppCompat Guest",
            versionName = "2.0.0",
            versionCode = 20L,
            baseApkPath = "/sandbox/base.apk",
            nativeLibDir = "/sandbox/lib/arm64",
            theme = 0x7f130010,
            flags = 0x00000004,
            minSdkVersion = 28,
            metaData = listOf(
                VirtualMetaEntry("app.env", VirtualMetaEntry.TYPE_STRING, "prod"),
                VirtualMetaEntry("app.version", VirtualMetaEntry.TYPE_INT, "42"),
            ),
            components = listOf(
                VirtualComponentRecord(
                    packageName = "com.example.appcompat",
                    className = "com.example.appcompat.MainActivity",
                    kind = VirtualComponentKind.ACTIVITY,
                    theme = 0x7f130022,
                    launchMode = 1,
                    configChanges = 0x0080,
                    isTranslucent = true,
                    metaData = listOf(
                        VirtualMetaEntry("androidx.startup", VirtualMetaEntry.TYPE_BOOLEAN, "true"),
                    ),
                ),
            ),
        )

        val encoded = json.encodeToString(original.toDto())
        val decoded = json.decodeFromString<com.modlab.sandbox.engine.sandbox.ipc.VirtualPackageDto>(encoded).toDomain()

        assertEquals(original, decoded)
    }
}
