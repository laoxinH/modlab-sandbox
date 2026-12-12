package com.modlab.sandbox.core.data.mapper

import com.modlab.sandbox.core.data.local.entity.ModuleScopeEntity
import com.modlab.sandbox.core.data.local.entity.VirtualAppEntity
import com.modlab.sandbox.core.data.local.entity.XposedModuleEntity
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DatabaseMappersTest {
    @Test
    fun `VirtualApp maps cleanly to entity and back`() {
        val domain = VirtualApp(
            packageName = "com.example.guest",
            label = "Guest",
            versionName = "1.2.3",
            versionCode = 123L,
            userId = 0,
            isRunning = true,
        )
        val entity = domain.toEntity(installedAtMs = 999L)
        assertEquals(
            VirtualAppEntity(
                packageName = "com.example.guest",
                userId = 0,
                label = "Guest",
                versionName = "1.2.3",
                versionCode = 123L,
                installedAtMs = 999L,
            ),
            entity,
        )
        assertEquals(domain.copy(isRunning = false), entity.toDomain())
        assertEquals(domain, entity.toDomain(isRunning = true))
    }

    @Test
    fun `XposedModule maps known and unknown sources safely`() {
        val hostModule = XposedModule(
            packageName = "com.mod.host",
            name = "Host Mod",
            versionName = "3.0",
            apiVersion = 102,
            source = ModuleSource.HOST_INSTALLED,
            apkPath = "/data/app/host.apk",
            isEnabled = true,
        )
        assertEquals(hostModule, hostModule.toEntity(updatedAtMs = 500L).toDomain())

        val unknownSourceEntity = XposedModuleEntity(
            packageName = "com.mod.legacy",
            name = "Legacy",
            versionName = "1.0",
            apiVersion = 102,
            source = "UNKNOWN_VALUE",
            apkPath = "/tmp/a.apk",
            isEnabled = false,
        )
        assertEquals(ModuleSource.LOCAL_IMPORTED, unknownSourceEntity.toDomain().source)
    }

    @Test
    fun `ModuleScope maps cleanly to entity and back with userId`() {
        val scope = ModuleScope(
            modulePackageName = "com.mod.one",
            targetPackageName = "com.target.app",
            userId = 2,
        )
        val entity = scope.toEntity()
        assertEquals(ModuleScopeEntity("com.mod.one", "com.target.app", 2), entity)
        assertEquals(scope, entity.toDomain())
    }
}
