package com.modlab.sandbox.core.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.modlab.sandbox.core.data.local.entity.VirtualAppEntity
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.flow.Flow

@Dao
interface VirtualAppDao {
    @Query("SELECT * FROM virtual_apps WHERE user_id = :userId ORDER BY label ASC, package_name ASC")
    fun observeAll(userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<List<VirtualAppEntity>>

    @Query("SELECT * FROM virtual_apps ORDER BY label ASC, package_name ASC, user_id ASC")
    fun observeAllUsers(): Flow<List<VirtualAppEntity>>

    @Query("SELECT user_id FROM virtual_apps WHERE package_name = :packageName ORDER BY user_id ASC")
    suspend fun getUserIdsForPackage(packageName: String): List<Int>

    @Query("SELECT COUNT(*) FROM virtual_apps WHERE package_name = :packageName")
    suspend fun countAllInstances(packageName: String): Int

    @Query("SELECT * FROM virtual_apps WHERE package_name = :packageName AND user_id = :userId LIMIT 1")
    suspend fun getByPackage(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): VirtualAppEntity?

    @Upsert
    suspend fun upsert(entity: VirtualAppEntity)

    @Upsert
    suspend fun upsertAll(entities: List<VirtualAppEntity>)

    @Query(
        "UPDATE virtual_apps SET display_alias = :displayAlias WHERE package_name = :packageName AND user_id = :userId",
    )
    suspend fun updateDisplayAlias(packageName: String, userId: Int, displayAlias: String?): Int

    @Query("DELETE FROM virtual_apps WHERE package_name = :packageName AND user_id = :userId")
    suspend fun delete(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Int

    @Query("SELECT COUNT(*) FROM virtual_apps WHERE user_id = :userId")
    suspend fun count(userId: Int = VirtualApp.DEFAULT_USER_ID): Int
}
