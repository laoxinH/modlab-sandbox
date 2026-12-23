package com.modlab.sandbox.core.data.repository

import app.cash.turbine.test
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.local.dao.ModuleScopeDao
import com.modlab.sandbox.core.data.local.dao.XposedModuleDao
import com.modlab.sandbox.core.data.local.entity.ModuleScopeEntity
import com.modlab.sandbox.core.data.local.entity.XposedModuleEntity
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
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

private class ModuleTestDispatchers(dispatcher: CoroutineDispatcher) : DispatcherProvider {
    override val io: CoroutineDispatcher = dispatcher
    override val default: CoroutineDispatcher = dispatcher
    override val main: CoroutineDispatcher = dispatcher
}

class XposedModuleRepositoryTest {
    private val moduleDao = mockk<XposedModuleDao>()
    private val scopeDao = mockk<ModuleScopeDao>()

    @Test
    fun `observeModules and scope observers emit domain models and storage errors`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultXposedModuleRepository(moduleDao, scopeDao, ModuleTestDispatchers(dispatcher))

        val entity = XposedModuleEntity(
            packageName = "com.xp.demo",
            name = "Demo",
            versionName = "1.0",
            apiVersion = 102,
            source = ModuleSource.HOST_INSTALLED.name,
            apkPath = "/data/app/demo.apk",
            isEnabled = true,
        )
        every { moduleDao.observeAll() } returns flowOf(listOf(entity))
        every { scopeDao.observeScopesForModule("com.xp.demo", 0) } returns flowOf(
            listOf(ModuleScopeEntity("com.xp.demo", "com.guest.app", 0)),
        )
        every { scopeDao.observeScopesForTarget("com.guest.app", 0) } returns flow {
            throw IOException("read error")
        }

        repo.observeModules().test {
            val result = assertInstanceOf(AppResult.Success::class.java, awaitItem())
            val modules = result.data as List<*>
            assertEquals(1, modules.size)
            awaitComplete()
        }

        repo.observeScopesForModule("com.xp.demo", 0).test {
            val result = assertInstanceOf(AppResult.Success::class.java, awaitItem())
            assertEquals(listOf(ModuleScope("com.xp.demo", "com.guest.app", 0)), result.data)
            awaitComplete()
        }

        repo.observeScopesForTarget("com.guest.app", 0).test {
            val failure = assertInstanceOf(AppResult.Failure::class.java, awaitItem())
            assertEquals(DefaultXposedModuleRepository.CODE_SCOPE_OBSERVE_FAILED, failure.error.code)
            awaitComplete()
        }
    }

    @Test
    fun `replaceScopes validates mismatches duplicates blank targets and persists valid list`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultXposedModuleRepository(moduleDao, scopeDao, ModuleTestDispatchers(dispatcher))
        coEvery { scopeDao.replaceScopesForModule(any(), any(), any()) } returns Unit

        val mismatch = repo.replaceScopes(
            modulePackageName = "com.xp.a",
            scopes = listOf(ModuleScope("com.xp.b", "com.guest.one")),
        )
        assertEquals(
            DefaultXposedModuleRepository.CODE_SCOPE_MISMATCH,
            (mismatch as AppResult.Failure).error.code,
        )

        val duplicate = repo.replaceScopes(
            modulePackageName = "com.xp.a",
            scopes = listOf(
                ModuleScope("com.xp.a", "com.guest.one"),
                ModuleScope("com.xp.a", "com.guest.one"),
            ),
        )
        assertEquals(
            DefaultXposedModuleRepository.CODE_SCOPE_DUPLICATE,
            (duplicate as AppResult.Failure).error.code,
        )

        val valid = repo.replaceScopes(
            modulePackageName = "com.xp.a",
            scopes = listOf(
                ModuleScope("com.xp.a", "com.guest.one"),
                ModuleScope("com.xp.a", "com.guest.two"),
            ),
            userId = 0,
        )
        assertEquals(AppResult.Success(Unit), valid)
        coVerify(exactly = 1) {
            scopeDao.replaceScopesForModule(
                "com.xp.a",
                0,
                listOf(
                    ModuleScopeEntity("com.xp.a", "com.guest.one", 0),
                    ModuleScopeEntity("com.xp.a", "com.guest.two", 0),
                ),
            )
        }
    }

    @Test
    fun `module mutations enabled query and cancellation rethrow behave per contract`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DefaultXposedModuleRepository(moduleDao, scopeDao, ModuleTestDispatchers(dispatcher))
        val module = XposedModule(
            packageName = "com.xp.a",
            name = "Mod A",
            versionName = "1.0",
            apiVersion = 102,
            source = ModuleSource.LOCAL_IMPORTED,
            apkPath = "/tmp/a.apk",
            isEnabled = false,
        )

        coEvery { moduleDao.upsert(any()) } returns Unit
        coEvery { moduleDao.upsertAll(any()) } returns Unit
        coEvery { moduleDao.updateEnabled("com.xp.a", true, any()) } returns 1
        coEvery { scopeDao.deleteAllScopesForModule("com.xp.a") } returns 2
        coEvery { moduleDao.delete("com.xp.a") } returns 1
        coEvery { scopeDao.getEnabledModulePackagesForTarget("com.guest.one", 0) } returns listOf("com.xp.a")

        assertEquals(AppResult.Success(Unit), repo.upsertModule(module))
        assertEquals(AppResult.Success(Unit), repo.upsertModules(listOf(module)))
        assertEquals(AppResult.Success(true), repo.setModuleEnabled("com.xp.a", true))
        assertEquals(AppResult.Success(true), repo.deleteModule("com.xp.a"))
        coVerify(exactly = 1) { scopeDao.deleteAllScopesForModule("com.xp.a") }
        coVerify(exactly = 1) { moduleDao.delete("com.xp.a") }
        assertEquals(AppResult.Success(listOf("com.xp.a")), repo.getEnabledModulesForTarget("com.guest.one"))

        val invalidBatch = repo.upsertModules(listOf(module.copy(packageName = "")))
        assertInstanceOf(AppError.Validation::class.java, (invalidBatch as AppResult.Failure).error)

        coEvery { moduleDao.getByPackage("com.cancel") } throws CancellationException("cancel")
        val thrown = runCatching { repo.getModule("com.cancel") }.exceptionOrNull()
        assertInstanceOf(CancellationException::class.java, thrown)
    }
}
