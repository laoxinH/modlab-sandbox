package com.modlab.sandbox.di

import com.modlab.sandbox.engine.api.EngineDiagnosticsProvider
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.engine.api.XposedModuleController
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.controller.ModLabSandboxAppController
import com.modlab.sandbox.engine.sandbox.controller.ModLabXposedModuleController
import com.modlab.sandbox.engine.sandbox.diagnostics.ModLabEngineDiagnosticsProvider
import com.modlab.sandbox.engine.sandbox.persistence.IconBadgePolicyProvider
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.SharedPublicDirectoriesProvider
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Root `:app` Hilt wiring connecting `engine:api` contracts and `engine:sandbox` persistence
 * to production implementations backed by `core:data`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppEngineModule {
    @Binds
    @Singleton
    abstract fun bindSandboxPersistenceAdapter(impl: CoreDataSandboxPersistenceAdapter): SandboxPersistenceAdapter

    @Binds
    @Singleton
    abstract fun bindSharedPublicDirectoriesProvider(
        impl: CoreDataSharedPublicDirectoriesProvider,
    ): SharedPublicDirectoriesProvider

    @Binds
    @Singleton
    abstract fun bindStealthPolicyProvider(impl: CoreDataStealthPolicyProvider): StealthPolicyProvider

    @Binds
    @Singleton
    abstract fun bindIconBadgePolicyProvider(impl: CoreDataIconBadgePolicyProvider): IconBadgePolicyProvider

    @Binds
    @Singleton
    abstract fun bindSandboxAppController(impl: ModLabSandboxAppController): SandboxAppController

    @Binds
    @Singleton
    abstract fun bindXposedModuleController(impl: ModLabXposedModuleController): XposedModuleController

    @Binds
    @Singleton
    abstract fun bindEngineDiagnosticsProvider(impl: ModLabEngineDiagnosticsProvider): EngineDiagnosticsProvider

    @Binds
    @Singleton
    abstract fun bindBootstrapTelemetrySink(impl: ModLabEngineDiagnosticsProvider): BootstrapTelemetrySink
}
