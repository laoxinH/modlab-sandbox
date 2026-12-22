package com.modlab.sandbox.core.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.modlab.sandbox.core.data.local.dao.AppStealthPolicyDao
import com.modlab.sandbox.core.data.local.dao.ModuleScopeDao
import com.modlab.sandbox.core.data.local.dao.VirtualAppDao
import com.modlab.sandbox.core.data.local.dao.XposedModuleDao
import com.modlab.sandbox.core.data.local.entity.AppStealthPolicyEntity
import com.modlab.sandbox.core.data.local.entity.ModuleScopeEntity
import com.modlab.sandbox.core.data.local.entity.VirtualAppEntity
import com.modlab.sandbox.core.data.local.entity.XposedModuleEntity

@Database(
    entities = [
        VirtualAppEntity::class,
        XposedModuleEntity::class,
        ModuleScopeEntity::class,
        AppStealthPolicyEntity::class,
    ],
    version = 6,
    exportSchema = false,
)
abstract class ModLabDatabase : RoomDatabase() {
    abstract fun virtualAppDao(): VirtualAppDao

    abstract fun xposedModuleDao(): XposedModuleDao

    abstract fun moduleScopeDao(): ModuleScopeDao

    abstract fun appStealthPolicyDao(): AppStealthPolicyDao

    companion object {
        const val DATABASE_NAME = "modlab_sandbox.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE virtual_apps ADD COLUMN display_alias TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE xposed_modules ADD COLUMN default_scopes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE xposed_modules ADD COLUMN static_scope INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE xposed_modules ADD COLUMN settings_activity TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE xposed_modules ADD COLUMN has_xposed_service INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `app_stealth_policies` (
                        `package_name` TEXT NOT NULL,
                        `user_id` INTEGER NOT NULL,
                        `mode` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `hide_proc_maps_and_mount_info` INTEGER NOT NULL,
                        `spoof_original_signature` INTEGER NOT NULL,
                        `hide_host_and_xposed_packages` INTEGER NOT NULL,
                        `spoof_process_and_code_path` INTEGER NOT NULL,
                        `lazy_load_xposed_runtime` INTEGER NOT NULL,
                        `intercept_raw_syscall` INTEGER NOT NULL,
                        `spoofed_installer_package` TEXT NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`package_name`, `user_id`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE xposed_modules ADD COLUMN hosting_mode TEXT NOT NULL DEFAULT 'HOST_DIRECT'",
                )
                db.execSQL(
                    "ALTER TABLE xposed_modules ADD COLUMN advertise_system_cap_compat INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE xposed_modules ADD COLUMN has_custom_content_provider INTEGER NOT NULL DEFAULT 0",
                )
            }
        }
    }
}
