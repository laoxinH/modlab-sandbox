package com.modlab.sandbox.engine.sandbox.di

import android.content.Context
import com.modlab.sandbox.engine.sandbox.diagnostics.AndroidRuntimeLogCollector
import com.modlab.sandbox.engine.sandbox.diagnostics.GuestCrashAndLaunchLogRecorder
import com.modlab.sandbox.engine.sandbox.diagnostics.RuntimeLogCollector
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.logsDir
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * Provides runtime launch/crash log collection collaborators for `engine:sandbox`.
 */
@Module
@InstallIn(SingletonComponent::class)
object SandboxDiagnosticsModule {
    @Provides
    @Singleton
    fun provideGuestCrashAndLaunchLogRecorder(pathLayout: SandboxPathLayout): GuestCrashAndLaunchLogRecorder =
        GuestCrashAndLaunchLogRecorder(File(pathLayout.logsDir()))

    @Provides
    @Singleton
    fun provideRuntimeLogCollector(@ApplicationContext context: Context): RuntimeLogCollector =
        AndroidRuntimeLogCollector(context)
}
