package com.modlab.sandbox.core.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.modlab.sandbox.core.data.local.entity.ModuleScopeEntity
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.flow.Flow

@Dao
interface ModuleScopeDao {
    @Query(
        """
        SELECT * FROM module_scopes
        WHERE module_package_name = :modulePackageName AND user_id = :userId
        ORDER BY target_package_name ASC
        """,
    )
    fun observeScopesForModule(
        modulePackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Flow<List<ModuleScopeEntity>>

    @Query(
        """
        SELECT * FROM module_scopes
        WHERE target_package_name = :targetPackageName AND user_id = :userId
        ORDER BY module_package_name ASC
        """,
    )
    fun observeScopesForTarget(
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Flow<List<ModuleScopeEntity>>

    @Query("SELECT * FROM module_scopes WHERE user_id = :userId ORDER BY module_package_name ASC")
    fun observeAllScopes(userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<List<ModuleScopeEntity>>

    @Query(
        """
        SELECT s.module_package_name
        FROM module_scopes AS s
        INNER JOIN xposed_modules AS m ON m.package_name = s.module_package_name
        WHERE s.target_package_name = :targetPackageName
          AND s.user_id = :userId
          AND m.is_enabled = 1
        ORDER BY s.module_package_name ASC
        """,
    )
    suspend fun getEnabledModulePackagesForTarget(
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): List<String>

    @Upsert
    suspend fun upsertAll(scopes: List<ModuleScopeEntity>)

    @Query(
        """
        DELETE FROM module_scopes
        WHERE module_package_name = :modulePackageName
          AND target_package_name = :targetPackageName
          AND user_id = :userId
        """,
    )
    suspend fun deleteScope(
        modulePackageName: String,
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Int

    @Query("DELETE FROM module_scopes WHERE module_package_name = :modulePackageName AND user_id = :userId")
    suspend fun deleteScopesForModule(modulePackageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Int

    @Query("DELETE FROM module_scopes WHERE target_package_name = :targetPackageName AND user_id = :userId")
    suspend fun deleteScopesForTarget(targetPackageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Int

    @Query(
        """
        SELECT * FROM module_scopes
        WHERE module_package_name = :modulePackageName
        ORDER BY target_package_name ASC, user_id ASC
        """,
    )
    fun observeAllScopesForModule(modulePackageName: String): Flow<List<ModuleScopeEntity>>

    @Query("DELETE FROM module_scopes WHERE module_package_name = :modulePackageName")
    suspend fun deleteAllScopesForModule(modulePackageName: String): Int

    @Transaction
    suspend fun replaceScopesForModule(modulePackageName: String, userId: Int, scopes: List<ModuleScopeEntity>) {
        deleteScopesForModule(modulePackageName, userId)
        if (scopes.isNotEmpty()) {
            upsertAll(scopes)
        }
    }

    @Transaction
    suspend fun replaceAllScopesForModule(modulePackageName: String, scopes: List<ModuleScopeEntity>) {
        deleteAllScopesForModule(modulePackageName)
        if (scopes.isNotEmpty()) {
            upsertAll(scopes)
        }
    }
}
