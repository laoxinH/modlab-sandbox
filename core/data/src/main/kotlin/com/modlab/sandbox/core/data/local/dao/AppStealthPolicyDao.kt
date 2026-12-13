package com.modlab.sandbox.core.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.modlab.sandbox.core.data.local.entity.AppStealthPolicyEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AppStealthPolicyDao {
    @Query("SELECT * FROM app_stealth_policies ORDER BY package_name ASC, user_id ASC")
    fun observeAll(): Flow<List<AppStealthPolicyEntity>>

    @Query("SELECT * FROM app_stealth_policies WHERE package_name = :packageName AND user_id = :userId LIMIT 1")
    fun observeForApp(packageName: String, userId: Int): Flow<AppStealthPolicyEntity?>

    @Query("SELECT * FROM app_stealth_policies WHERE package_name = :packageName AND user_id = :userId LIMIT 1")
    suspend fun getForApp(packageName: String, userId: Int): AppStealthPolicyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AppStealthPolicyEntity)

    @Query("DELETE FROM app_stealth_policies WHERE package_name = :packageName AND user_id = :userId")
    suspend fun deleteForApp(packageName: String, userId: Int): Int
}
