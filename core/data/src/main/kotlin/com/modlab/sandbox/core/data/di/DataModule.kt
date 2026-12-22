package com.modlab.sandbox.core.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.modlab.sandbox.core.data.local.ModLabDatabase
import com.modlab.sandbox.core.data.local.dao.AppStealthPolicyDao
import com.modlab.sandbox.core.data.local.dao.ModuleScopeDao
import com.modlab.sandbox.core.data.local.dao.VirtualAppDao
import com.modlab.sandbox.core.data.local.dao.XposedModuleDao
import com.modlab.sandbox.core.data.repository.AppStealthPolicyRepository
import com.modlab.sandbox.core.data.repository.DefaultAppStealthPolicyRepository
import com.modlab.sandbox.core.data.repository.DefaultSandboxAppRepository
import com.modlab.sandbox.core.data.repository.DefaultUserPreferencesRepository
import com.modlab.sandbox.core.data.repository.DefaultXposedModuleRepository
import com.modlab.sandbox.core.data.repository.SandboxAppRepository
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataStorageModule {
    private const val PREFERENCES_FILE_NAME = "modlab_user_preferences"

    @Provides
    @Singleton
    fun provideModLabDatabase(@ApplicationContext context: Context): ModLabDatabase = Room
        .databaseBuilder(
            context,
            ModLabDatabase::class.java,
            ModLabDatabase.DATABASE_NAME,
        )
        .addMigrations(
            ModLabDatabase.MIGRATION_1_2,
            ModLabDatabase.MIGRATION_2_3,
            ModLabDatabase.MIGRATION_3_4,
            ModLabDatabase.MIGRATION_4_5,
            ModLabDatabase.MIGRATION_5_6,
        )
        .build()

    @Provides
    fun provideVirtualAppDao(database: ModLabDatabase): VirtualAppDao = database.virtualAppDao()

    @Provides
    fun provideXposedModuleDao(database: ModLabDatabase): XposedModuleDao = database.xposedModuleDao()

    @Provides
    fun provideModuleScopeDao(database: ModLabDatabase): ModuleScopeDao = database.moduleScopeDao()

    @Provides
    fun provideAppStealthPolicyDao(database: ModLabDatabase): AppStealthPolicyDao = database.appStealthPolicyDao()

    @Provides
    @Singleton
    fun provideUserPreferencesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile(PREFERENCES_FILE_NAME) },
        )
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DataRepositoryModule {
    @Binds
    @Singleton
    abstract fun bindSandboxAppRepository(impl: DefaultSandboxAppRepository): SandboxAppRepository

    @Binds
    @Singleton
    abstract fun bindXposedModuleRepository(impl: DefaultXposedModuleRepository): XposedModuleRepository

    @Binds
    @Singleton
    abstract fun bindUserPreferencesRepository(impl: DefaultUserPreferencesRepository): UserPreferencesRepository

    @Binds
    @Singleton
    abstract fun bindAppStealthPolicyRepository(impl: DefaultAppStealthPolicyRepository): AppStealthPolicyRepository
}
