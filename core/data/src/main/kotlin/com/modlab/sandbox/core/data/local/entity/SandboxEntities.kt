package com.modlab.sandbox.core.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.modlab.sandbox.core.model.VirtualApp

@Entity(
    tableName = "virtual_apps",
    primaryKeys = ["package_name", "user_id"],
)
data class VirtualAppEntity(
    @ColumnInfo(name = "package_name")
    val packageName: String,
    @ColumnInfo(name = "user_id")
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    @ColumnInfo(name = "label")
    val label: String,
    @ColumnInfo(name = "version_name")
    val versionName: String,
    @ColumnInfo(name = "version_code")
    val versionCode: Long,
    @ColumnInfo(name = "installed_at_ms")
    val installedAtMs: Long = 0L,
    @ColumnInfo(name = "display_alias")
    val displayAlias: String? = null,
)

@Entity(tableName = "xposed_modules")
data class XposedModuleEntity(
    @PrimaryKey
    @ColumnInfo(name = "package_name")
    val packageName: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "version_name")
    val versionName: String,
    @ColumnInfo(name = "api_version")
    val apiVersion: Int,
    @ColumnInfo(name = "source")
    val source: String,
    @ColumnInfo(name = "apk_path")
    val apkPath: String,
    @ColumnInfo(name = "is_enabled")
    val isEnabled: Boolean = false,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long = 0L,
    @ColumnInfo(name = "default_scopes")
    val defaultScopes: String = "",
    @ColumnInfo(name = "static_scope")
    val staticScope: Boolean = false,
    @ColumnInfo(name = "settings_activity")
    val settingsActivity: String? = null,
    @ColumnInfo(name = "has_xposed_service")
    val hasXposedService: Boolean = false,
    @ColumnInfo(name = "hosting_mode")
    val hostingMode: String = com.modlab.sandbox.core.model.ModuleHostingMode.HOST_DIRECT.name,
    @ColumnInfo(name = "advertise_system_cap_compat")
    val advertiseSystemCapCompat: Boolean = false,
    @ColumnInfo(name = "has_custom_content_provider")
    val hasCustomContentProvider: Boolean = false,
)

@Entity(
    tableName = "module_scopes",
    primaryKeys = ["module_package_name", "target_package_name", "user_id"],
    foreignKeys = [
        ForeignKey(
            entity = XposedModuleEntity::class,
            parentColumns = ["package_name"],
            childColumns = ["module_package_name"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["module_package_name"]),
        Index(value = ["target_package_name", "user_id"]),
    ],
)
data class ModuleScopeEntity(
    @ColumnInfo(name = "module_package_name")
    val modulePackageName: String,
    @ColumnInfo(name = "target_package_name")
    val targetPackageName: String,
    @ColumnInfo(name = "user_id")
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
)

@Entity(
    tableName = "app_stealth_policies",
    primaryKeys = ["package_name", "user_id"],
)
data class AppStealthPolicyEntity(
    @ColumnInfo(name = "package_name")
    val packageName: String,
    @ColumnInfo(name = "user_id")
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    @ColumnInfo(name = "mode")
    val mode: String,
    @ColumnInfo(name = "enabled")
    val enabled: Boolean = false,
    @ColumnInfo(name = "hide_proc_maps_and_mount_info")
    val hideProcMapsAndMountInfo: Boolean = true,
    @ColumnInfo(name = "spoof_original_signature")
    val spoofOriginalSignature: Boolean = true,
    @ColumnInfo(name = "hide_host_and_xposed_packages")
    val hideHostAndXposedPackages: Boolean = true,
    @ColumnInfo(name = "spoof_process_and_code_path")
    val spoofProcessAndCodePath: Boolean = true,
    @ColumnInfo(name = "lazy_load_xposed_runtime")
    val lazyLoadXposedRuntime: Boolean = true,
    @ColumnInfo(name = "intercept_raw_syscall")
    val interceptRawSyscall: Boolean = false,
    @ColumnInfo(name = "spoofed_installer_package")
    val spoofedInstallerPackage: String = com.modlab.sandbox.core.model.StealthPolicy.DEFAULT_INSTALLER_PACKAGE,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long = 0L,
)
