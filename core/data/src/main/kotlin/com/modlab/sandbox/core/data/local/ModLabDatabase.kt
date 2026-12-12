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
    version = 2,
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
    }
}
