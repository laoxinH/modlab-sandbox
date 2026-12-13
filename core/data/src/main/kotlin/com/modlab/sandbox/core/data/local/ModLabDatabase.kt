package com.modlab.sandbox.core.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.modlab.sandbox.core.data.local.dao.ModuleScopeDao
import com.modlab.sandbox.core.data.local.dao.VirtualAppDao
import com.modlab.sandbox.core.data.local.dao.XposedModuleDao
import com.modlab.sandbox.core.data.local.entity.ModuleScopeEntity
import com.modlab.sandbox.core.data.local.entity.VirtualAppEntity
import com.modlab.sandbox.core.data.local.entity.XposedModuleEntity

@Database(
    entities = [
        VirtualAppEntity::class,
        XposedModuleEntity::class,
        ModuleScopeEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class ModLabDatabase : RoomDatabase() {
    abstract fun virtualAppDao(): VirtualAppDao

    abstract fun xposedModuleDao(): XposedModuleDao

    abstract fun moduleScopeDao(): ModuleScopeDao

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
    }
}
