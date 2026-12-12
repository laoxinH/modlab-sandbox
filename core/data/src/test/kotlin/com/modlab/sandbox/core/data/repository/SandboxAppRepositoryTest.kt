package com.modlab.sandbox.core.data.repository

import app.cash.turbine.test
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.local.dao.ModuleScopeDao
import com.modlab.sandbox.core.data.local.dao.VirtualAppDao
import com.modlab.sandbox.core.data.local.entity.VirtualAppEntity
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.io.IOException

private class LocalTestDispatchers(dispatcher: CoroutineDispatcher) : DispatcherProvider {
    override val io: CoroutineDispatcher = dispatcher
    override val default: CoroutineDispatcher = dispatcher
    override val main: CoroutineDispatcher = dispatcher
}

class SandboxAppRepositoryTest {
    private val virtualAppDao = mockk<VirtualAppDao>()
    private val moduleScopeDao = mockk<ModuleScopeDao>()

    @Test
    fun `observeApps emits mapped domain models and handles invalid userId`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultSandboxAppRepository(virtualAppDao, moduleScopeDao, LocalTestDispatchers(dispatcher))
        val entity = VirtualAppEntity("com.demo.app", 0, "Demo", "1.0", 1L, 100L)
        every { virtualAppDao.observeAll(0) } returns flowOf(listOf(entity))

        repo.observeApps(0).test {
            val item = awaitItem()
            val success = assertInstanceOf(AppResult.Success::class.java, item)
            assertEquals(listOf(VirtualApp("com.demo.app", "Demo", "1.0", 1L, 0, false)), success.data)
            awaitComplete()
        }

        repo.observeApps(-1).test {
            val failure = assertInstanceOf(AppResult.Failure::class.java, awaitItem())
            assertInstanceOf(AppError.Validation::class.java, failure.error)
            awaitComplete()
        }
    }

    @Test
    fun `observeApps converts DAO stream failure into AppError Storage`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultSandboxAppRepository(virtualAppDao, moduleScopeDao, LocalTestDispatchers(dispatcher))
        every { virtualAppDao.observeAll(0) } returns flow { throw IOException("db locked") }

        repo.observeApps(0).test {
            val failure = assertInstanceOf(AppResult.Failure::class.java, awaitItem())
            val storageError = assertInstanceOf(AppError.Storage::class.java, failure.error)
            assertEquals(DefaultSandboxAppRepository.CODE_OBSERVE_FAILED, storageError.code)
            awaitComplete()
        }
    }

    @Test
    fun `getApp upsertApp and deleteApp handle success validation and cleanup`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultSandboxAppRepository(virtualAppDao, moduleScopeDao, LocalTestDispatchers(dispatcher))
        val app = VirtualApp("com.demo.app", "Demo", "1.0", 1L)

        coEvery { virtualAppDao.upsert(any()) } returns Unit
        coEvery { virtualAppDao.getByPackage("com.demo.app", 0) } returns
            VirtualAppEntity("com.demo.app", 0, "Demo", "1.0", 1L)
        coEvery { moduleScopeDao.deleteScopesForTarget("com.demo.app", 0) } returns 2
        coEvery { virtualAppDao.delete("com.demo.app", 0) } returns 1

        assertEquals(AppResult.Success(Unit), repo.upsertApp(app))
        assertEquals(AppResult.Success(app), repo.getApp("com.demo.app"))
        assertEquals(AppResult.Success(true), repo.deleteApp("com.demo.app"))
        coVerify(exactly = 1) { moduleScopeDao.deleteScopesForTarget("com.demo.app", 0) }

        val blankResult = repo.getApp("  ")
        assertInstanceOf(AppError.Validation::class.java, (blankResult as AppResult.Failure).error)
    }

    @Test
    fun `observeAllApps and allocateNextUserId support multi-user clones`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultSandboxAppRepository(virtualAppDao, moduleScopeDao, LocalTestDispatchers(dispatcher))
        val primary = VirtualAppEntity("com.demo.app", 0, "Demo", "1.0", 1L, 100L, null)
        val clone = VirtualAppEntity("com.demo.app", 1, "Demo", "1.0", 1L, 200L, "Work")
        every { virtualAppDao.observeAllUsers() } returns flowOf(listOf(primary, clone))
        coEvery { virtualAppDao.getUserIdsForPackage("com.demo.app") } returns listOf(0, 1)

        repo.observeAllApps().test {
            val success = assertInstanceOf(AppResult.Success::class.java, awaitItem())
            assertEquals(
                listOf(
                    VirtualApp("com.demo.app", "Demo", "1.0", 1L, 0, false, null),
                    VirtualApp("com.demo.app", "Demo", "1.0", 1L, 1, false, "Work"),
                ),
                success.data,
            )
            awaitComplete()
        }

        assertEquals(AppResult.Success(2), repo.allocateNextUserId("com.demo.app"))
    }

    @Test
    fun `storage failure maps to AppError Storage and CancellationException is rethrown`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultSandboxAppRepository(virtualAppDao, moduleScopeDao, LocalTestDispatchers(dispatcher))

        coEvery { virtualAppDao.getByPackage("com.fail", 0) } throws IllegalStateException("disk corrupt")
        val failed = repo.getApp("com.fail")
        val storage = assertInstanceOf(AppError.Storage::class.java, (failed as AppResult.Failure).error)
        assertEquals(DefaultSandboxAppRepository.CODE_READ_FAILED, storage.code)

        coEvery { virtualAppDao.delete("com.cancel", 0) } throws CancellationException("cancelled")
        coEvery { moduleScopeDao.deleteScopesForTarget("com.cancel", 0) } returns 0
        val thrown = runCatching { repo.deleteApp("com.cancel") }.exceptionOrNull()
        assertInstanceOf(CancellationException::class.java, thrown)
    }
}
