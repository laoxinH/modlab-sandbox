package com.modlab.sandbox.core.data.repository

import androidx.sqlite.db.SupportSQLiteDatabase
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.local.ModLabDatabase
import com.modlab.sandbox.core.data.local.dao.AppStealthPolicyDao
import com.modlab.sandbox.core.data.local.entity.AppStealthPolicyEntity
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.AppStealthMode
import com.modlab.sandbox.core.model.AppStealthPolicyOverride
import com.modlab.sandbox.core.model.StealthPolicy
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppStealthPolicyRepositoryTest {
    private class InlineTestDispatchers(dispatcher: CoroutineDispatcher) : DispatcherProvider {
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
        override val main: CoroutineDispatcher = dispatcher
    }

    private class InMemoryStealthDao : AppStealthPolicyDao {
        private val entries = MutableStateFlow<Map<Pair<String, Int>, AppStealthPolicyEntity>>(emptyMap())

        override fun observeAll(): Flow<List<AppStealthPolicyEntity>> = entries.map { map ->
            map.values.sortedWith(compareBy<AppStealthPolicyEntity> { it.packageName }.thenBy { it.userId })
        }

        override fun observeForApp(packageName: String, userId: Int): Flow<AppStealthPolicyEntity?> =
            entries.map { it[packageName to userId] }

        override suspend fun getForApp(packageName: String, userId: Int): AppStealthPolicyEntity? =
            entries.value[packageName to userId]

        override suspend fun upsert(entity: AppStealthPolicyEntity) {
            entries.value = entries.value + ((entity.packageName to entity.userId) to entity)
        }

        override suspend fun deleteForApp(packageName: String, userId: Int): Int {
            val key = packageName to userId
            if (key !in entries.value) return 0
            entries.value = entries.value - key
            return 1
        }
    }

    @Test
    fun `save, observe, get, and clear per-app stealth overrides with resolveEffectivePolicy`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultAppStealthPolicyRepository(
            dao = InMemoryStealthDao(),
            dispatchers = InlineTestDispatchers(dispatcher),
            clock = { 123_456L },
        )
        val global = StealthPolicy(enabled = false, hideProcMapsAndMountInfo = true)
        val custom = StealthPolicy(
            enabled = true,
            hideProcMapsAndMountInfo = true,
            spoofOriginalSignature = false,
            interceptRawSyscall = true,
        )

        val saveRes = repo.saveOverride(
            AppStealthPolicyOverride(
                packageName = "com.example.sensitive",
                userId = 1,
                mode = AppStealthMode.CUSTOM,
                policy = custom,
            ),
        )
        assertInstanceOf(AppResult.Success::class.java, saveRes)

        val loaded = (repo.getOverrideForApp("com.example.sensitive", 1) as AppResult.Success).data
        requireNotNull(loaded)
        assertEquals(AppStealthMode.CUSTOM, loaded.mode)
        assertEquals(123_456L, loaded.updatedAtMs)
        assertEquals(custom, loaded.resolveEffectivePolicy(global))
        assertTrue(loaded.policy.isRawSyscallInterceptionActive)

        val inherited = loaded.copy(mode = AppStealthMode.FOLLOW_GLOBAL)
        assertEquals(global, inherited.resolveEffectivePolicy(global))
        assertFalse(global.isRawSyscallInterceptionActive)

        val all = (repo.observeAllOverrides().first() as AppResult.Success).data
        assertEquals(1, all.size)

        val cleared = (repo.clearOverride("com.example.sensitive", 1) as AppResult.Success).data
        assertTrue(cleared)
        assertNull((repo.getOverrideForApp("com.example.sensitive", 1) as AppResult.Success).data)
    }

    @Test
    fun `rejects blank packageName and negative userId with Validation error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultAppStealthPolicyRepository(InMemoryStealthDao(), InlineTestDispatchers(dispatcher))

        val blankRes = repo.getOverrideForApp("  ", 0)
        val blankErr = assertInstanceOf(AppResult.Failure::class.java, blankRes).error
        assertInstanceOf(AppError.Validation::class.java, blankErr)

        val negRes = repo.clearOverride("com.example.app", -1)
        val negErr = assertInstanceOf(AppResult.Failure::class.java, negRes).error
        assertInstanceOf(AppError.Validation::class.java, negErr)
    }

    @Test
    fun `MIGRATION_4_5 creates app_stealth_policies table without dropping existing tables`() {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        ModLabDatabase.MIGRATION_4_5.migrate(db)
        verify(exactly = 1) {
            db.execSQL(
                match { sql ->
                    sql.contains("CREATE TABLE IF NOT EXISTS `app_stealth_policies`") &&
                        sql.contains("`intercept_raw_syscall`") &&
                        sql.contains("PRIMARY KEY(`package_name`, `user_id`)")
                },
            )
        }
    }
}
