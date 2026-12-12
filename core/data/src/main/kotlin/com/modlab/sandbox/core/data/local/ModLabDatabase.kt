package com.modlab.sandbox.core.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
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
    version = 1,
    exportSchema = false,
)
abstract class ModLabDatabase : RoomDatabase() {
    abstract fun virtualAppDao(): VirtualAppDao

    abstract fun xposedModuleDao(): XposedModuleDao

    abstract fun moduleScopeDao(): ModuleScopeDao

    companion object {
        const val DATABASE_NAME = "modlab_sandbox.db"
    }
}
