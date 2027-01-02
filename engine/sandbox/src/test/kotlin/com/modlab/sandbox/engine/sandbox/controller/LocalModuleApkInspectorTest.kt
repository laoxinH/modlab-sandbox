package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.LocalModuleApkPreview
import com.modlab.sandbox.engine.api.ModuleVersionChangeKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LocalModuleApkInspectorTest {
    private val baseExisting = XposedModule(
        packageName = "com.example.mod",
        name = "Demo Mod",
        versionName = "2.0.0",
        apiVersion = 102,
        source = ModuleSource.LOCAL_IMPORTED,
        apkPath = "/sandbox/modules/mod.apk",
    )

    @Test
    fun `versionChangeKind compares version codes and falls back to versionName`() {
        val upgrade = LocalModuleApkPreview(
            apkPath = "/cache/v3.apk",
            candidate = baseExisting.copy(versionName = "3.0.0"),
            targetVersionCode = 300L,
            existingModule = baseExisting,
            existingVersionCode = 200L,
            isInstalledOnHost = false,
        )
        val downgrade = upgrade.copy(
            candidate = baseExisting.copy(versionName = "1.0.0"),
            targetVersionCode = 100L,
        )
        val sameByCode = upgrade.copy(
            candidate = baseExisting.copy(versionName = "2.0.0"),
            targetVersionCode = 200L,
        )
        val sameByName = upgrade.copy(
            candidate = baseExisting.copy(versionName = "2.0.0"),
            targetVersionCode = null,
            existingVersionCode = null,
        )
        val unknown = upgrade.copy(
            candidate = baseExisting.copy(versionName = "2.1.0"),
            targetVersionCode = null,
            existingVersionCode = null,
        )
        val fresh = upgrade.copy(existingModule = null)

        assertEquals(ModuleVersionChangeKind.UPGRADE, upgrade.versionChangeKind)
        assertEquals(ModuleVersionChangeKind.DOWNGRADE, downgrade.versionChangeKind)
        assertEquals(ModuleVersionChangeKind.SAME_VERSION, sameByCode.versionChangeKind)
        assertEquals(ModuleVersionChangeKind.SAME_VERSION, sameByName.versionChangeKind)
        assertEquals(ModuleVersionChangeKind.UNKNOWN, unknown.versionChangeKind)
        assertEquals(ModuleVersionChangeKind.UNKNOWN, fresh.versionChangeKind)
    }
}
