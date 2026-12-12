package com.modlab.sandbox.core.common.di

import com.modlab.sandbox.core.common.DefaultDispatcherProvider
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.common.logging.AndroidModLabLogger
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CommonModule {
    @Provides
    @Singleton
    fun provideDispatcherProvider(): DispatcherProvider = DefaultDispatcherProvider

    @Provides
    @Singleton
    fun provideModLabLogger(): ModLabLogger = AndroidModLabLogger()

    @Provides
    @Singleton
    fun provideHiddenApiReflector(): HiddenApiReflector = HiddenApiReflector()

    @Provides
    @Singleton
    fun provideSandboxIconMemoryCache(): SandboxIconMemoryCache = SandboxIconMemoryCache.shared
}
