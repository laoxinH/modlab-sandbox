package com.modlab.sandbox.di

import app.cash.turbine.test
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.AppStealthPolicyRepository
import com.modlab.sandbox.core.data.repository.SandboxAppRepository
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.AppStealthMode
import com.modlab.sandbox.core.model.AppStealthPolicyOverride
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.testing.TestFixtures
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CoreDataSandboxPersistenceAdapterTest {
    private val appRepository: SandboxAppRepository = mockk()
    private val moduleRepository: XposedModuleRepository = mockk()
    private val adapter = CoreDataSandboxPersistenceAdapter(appRepository, moduleRepository)

    @Test
    fun `delegates virtual app CRUD and observation preserving AppResult`() = runTest {
        val app = TestFixtures.virtualApp(packageName = "com.example.guest", userId = 0)
        val failure = AppResult.Failure(TestFixtures.storageError(location = "room:virtual_apps"))
        every { appRepository.observeApps(0) } returns flowOf(AppResult.Success(listOf(app)))
        coEvery { appRepository.getApp("com.example.guest", 0) } returns AppResult.Success(app)
        coEvery { appRepository.upsertApp(app) } returns AppResult.Success(Unit)
        coEvery { appRepository.deleteApp("com.example.guest", 0) } returns failure

        adapter.observeApps(0).test {
            assertEquals(AppResult.Success(listOf(app)), awaitItem())
            awaitComplete()
        }
        assertEquals(AppResult.Success(app), adapter.getApp("com.example.guest", 0))
        assertEquals(AppResult.Success(Unit), adapter.upsertApp(app))
        assertEquals(failure, adapter.deleteApp("com.example.guest", 0))
        coVerify(exactly = 1) { appRepository.upsertApp(app) }
    }

    @Test
    fun `delegates Xposed module operations preserving AppResult`() = runTest {
        val module = TestFixtures.xposedModule(packageName = "com.example.mod")
        val modules = listOf(module)
        every { moduleRepository.observeModules() } returns flowOf(AppResult.Success(modules))
        coEvery { moduleRepository.getModule(module.packageName) } returns AppResult.Success(module)
        coEvery { moduleRepository.upsertModule(module) } returns AppResult.Success(Unit)
        coEvery { moduleRepository.upsertModules(modules) } returns AppResult.Success(Unit)
        coEvery { moduleRepository.setModuleEnabled(module.packageName, false) } returns AppResult.Success(true)
        coEvery { moduleRepository.deleteModule(module.packageName) } returns AppResult.Success(true)

        adapter.observeModules().test {
            assertEquals(AppResult.Success(modules), awaitItem())
            awaitComplete()
        }
        assertEquals(AppResult.Success(module), adapter.getModule(module.packageName))
        assertEquals(AppResult.Success(Unit), adapter.upsertModule(module))
        assertEquals(AppResult.Success(Unit), adapter.upsertModules(modules))
        assertEquals(AppResult.Success(true), adapter.setModuleEnabled(module.packageName, false))
        assertEquals(AppResult.Success(true), adapter.deleteModule(module.packageName))
    }

    @Test
    fun `delegates scope observation replacement and target lookup`() = runTest {
        val scope = TestFixtures.moduleScope(
            modulePackageName = "com.example.mod",
            targetPackageName = "com.example.target",
            userId = 0,
        )
        every { moduleRepository.observeScopesForModule("com.example.mod", 0) } returns flowOf(
            AppResult.Success(listOf(scope)),
        )
        coEvery { moduleRepository.replaceScopes("com.example.mod", listOf(scope), 0) } returns AppResult.Success(Unit)
        every { moduleRepository.observeScopesForTarget("com.example.target", 0) } returns flowOf(
            AppResult.Success(listOf(scope)),
        )

        adapter.observeScopesForModule("com.example.mod", 0).test {
            assertEquals(AppResult.Success(listOf(scope)), awaitItem())
            awaitComplete()
        }
        assertEquals(AppResult.Success(Unit), adapter.replaceScopes("com.example.mod", listOf(scope), 0))
        assertEquals(AppResult.Success(listOf(scope)), adapter.getScopesForTarget("com.example.target", 0))
    }

    @Test
    fun `propagates repository failure from getScopesForTarget without remapping`() = runTest {
        val failure = AppResult.Failure(TestFixtures.storageError(location = "room:module_scopes"))
        every { moduleRepository.observeScopesForTarget("com.example.target", 0) } returns flowOf(failure)

        val result = adapter.getScopesForTarget("com.example.target", 0)
        assertEquals(failure, result)
    }

    @Test
    fun `maps empty target scope stream and unexpected suspend exception to structured storage error`() = runTest {
        every { moduleRepository.observeScopesForTarget("com.example.target", 0) } returns emptyFlow()
        val ioBoom = IllegalStateException("database disk corrupt")
        coEvery { appRepository.getApp("com.example.guest", 0) } throws ioBoom

        val scopeFailure = assertInstanceOf(
            AppResult.Failure::class.java,
            adapter.getScopesForTarget("com.example.target", 0),
        )
        val scopeError = assertInstanceOf(AppError.Storage::class.java, scopeFailure.error)
        assertEquals(CoreDataSandboxPersistenceAdapter.CODE_BRIDGE_FAILED, scopeError.code)

        val appFailure = assertInstanceOf(
            AppResult.Failure::class.java,
            adapter.getApp("com.example.guest", 0),
        )
        val appError = assertInstanceOf(AppError.Storage::class.java, appFailure.error)
        assertEquals(CoreDataSandboxPersistenceAdapter.CODE_BRIDGE_FAILED, appError.code)
        assertSame(ioBoom, appError.cause)
    }

    @Test
    fun `maps unexpected upstream flow exception to structured storage error`() = runTest {
        val boom = IllegalStateException("room invalidated")
        every { appRepository.observeApps(0) } returns flow { throw boom }

        adapter.observeApps(0).test {
            val failure = assertInstanceOf(AppResult.Failure::class.java, awaitItem())
            val storageError = assertInstanceOf(AppError.Storage::class.java, failure.error)
            assertEquals(CoreDataSandboxPersistenceAdapter.CODE_BRIDGE_FAILED, storageError.code)
            assertSame(boom, storageError.cause)
            awaitComplete()
        }
    }

    @Test
    fun `rethrows CancellationException from suspend and flow bridge calls`() {
        val cancel = CancellationException("caller cancelled")
        coEvery { appRepository.upsertApp(any()) } throws cancel
        every { moduleRepository.observeModules() } returns flow { throw cancel }
        every { moduleRepository.observeScopesForTarget("com.example.target", 0) } returns flow { throw cancel }

        val thrownUpsert = assertThrows(CancellationException::class.java) {
            runTest { adapter.upsertApp(TestFixtures.virtualApp()) }
        }
        assertSame(cancel, thrownUpsert)

        val thrownScope = assertThrows(CancellationException::class.java) {
            runTest { adapter.getScopesForTarget("com.example.target", 0) }
        }
        assertSame(cancel, thrownScope)

        val thrownFlow = assertThrows(CancellationException::class.java) {
            runTest {
                adapter.observeModules().collect {}
            }
        }
        assertSame(cancel, thrownFlow)
    }

    @Test
    fun `CoreDataStealthPolicyProvider resolves global policy and per-app overrides with fallback`() = runTest {
        val prefsRepo: UserPreferencesRepository = mockk()
        val appStealthRepo: AppStealthPolicyRepository = mockk()
        val provider = CoreDataStealthPolicyProvider(prefsRepo, appStealthRepo)
        val globalPolicy = StealthPolicy(
            enabled = true,
            hideProcMapsAndMountInfo = true,
            spoofOriginalSignature = false,
            spoofedInstallerPackage = "com.android.vending",
        )
        val appOverridePolicy = StealthPolicy(
            enabled = true,
            hideProcMapsAndMountInfo = false,
            spoofOriginalSignature = true,
            spoofProcessAndCodePath = true,
        )
        every { prefsRepo.observePreferences() } returns flowOf(
            AppResult.Success(UserPreferences(stealthPolicy = globalPolicy)),
        )
        coEvery { appStealthRepo.getOverrideForApp("com.example.custom", 0) } returns AppResult.Success(
            AppStealthPolicyOverride(
                packageName = "com.example.custom",
                userId = 0,
                mode = AppStealthMode.CUSTOM,
                policy = appOverridePolicy,
            ),
        )
        coEvery { appStealthRepo.getOverrideForApp("com.example.follow", 0) } returns AppResult.Success(null)

        assertEquals(globalPolicy, provider.getStealthPolicy())
        assertEquals(appOverridePolicy, provider.getStealthPolicyForApp("com.example.custom", 0))
        assertEquals(globalPolicy, provider.getStealthPolicyForApp("com.example.follow", 0))

        every { prefsRepo.observePreferences() } returns flowOf(
            AppResult.Failure(TestFixtures.storageError(location = "datastore:user_preferences")),
        )
        assertEquals(StealthPolicy(), provider.getStealthPolicy())
    }

    @Test
    fun `CoreDataIconBadgePolicyProvider reads UserPreferences iconBadgePolicy and falls back on failure`() = runTest {
        val prefsRepo: UserPreferencesRepository = mockk()
        val provider = CoreDataIconBadgePolicyProvider(prefsRepo)
        val customPolicy = IconBadgePolicy(enabled = false, position = IconBadgePosition.BOTTOM_START)

        every { prefsRepo.observePreferences() } returns flowOf(
            AppResult.Success(UserPreferences(iconBadgePolicy = customPolicy)),
        )
        assertEquals(customPolicy, provider.getIconBadgePolicy())

        every { prefsRepo.observePreferences() } returns flowOf(
            AppResult.Failure(TestFixtures.storageError(location = "datastore:user_preferences")),
        )
        assertEquals(IconBadgePolicy(), provider.getIconBadgePolicy())
    }
}
