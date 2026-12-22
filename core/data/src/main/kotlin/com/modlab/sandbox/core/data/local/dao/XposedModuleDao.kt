package com.modlab.sandbox.core.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.modlab.sandbox.core.data.local.entity.XposedModuleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface XposedModuleDao {
    @Query("SELECT * FROM xposed_modules ORDER BY name ASC, package_name ASC")
    fun observeAll(): Flow<List<XposedModuleEntity>>

    @Query("SELECT * FROM xposed_modules WHERE is_enabled = 1 ORDER BY name ASC, package_name ASC")
    fun observeEnabled(): Flow<List<XposedModuleEntity>>

    @Query("SELECT * FROM xposed_modules WHERE package_name = :packageName LIMIT 1")
    suspend fun getByPackage(packageName: String): XposedModuleEntity?

    @Upsert
    suspend fun upsert(entity: XposedModuleEntity)

    @Upsert
    suspend fun upsertAll(entities: List<XposedModuleEntity>)

    @Query(
        """
        UPDATE xposed_modules
        SET is_enabled = :enabled, updated_at_ms = :updatedAtMs
        WHERE package_name = :packageName
        """,
    )
    suspend fun updateEnabled(packageName: String, enabled: Boolean, updatedAtMs: Long): Int

    @Query(
        """
        UPDATE xposed_modules
        SET hosting_mode = :hostingMode,
            advertise_system_cap_compat = :advertiseSystemCapCompat,
            updated_at_ms = :updatedAtMs
        WHERE package_name = :packageName
        """,
    )
    suspend fun updateCompatOptions(
        packageName: String,
        hostingMode: String,
        advertiseSystemCapCompat: Boolean,
        updatedAtMs: Long,
    ): Int

    @Query("DELETE FROM xposed_modules WHERE package_name = :packageName")
    suspend fun delete(packageName: String): Int
}
