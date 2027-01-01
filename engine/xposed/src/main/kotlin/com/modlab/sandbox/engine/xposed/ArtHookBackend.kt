package com.modlab.sandbox.engine.xposed

import com.modlab.sandbox.core.error.AppResult
import java.lang.reflect.Executable
import java.lang.reflect.Method

/**
 * Abstraction over the ART method-hooking backend (LSPlant in production, fake in JVM tests).
 */
interface ArtHookBackend {
    fun isAvailable(): Boolean

    fun initialize(): AppResult<Unit>

    fun hook(target: Executable, hookerObject: Any, callbackMethod: Method): AppResult<Executable>

    fun unhook(target: Executable): AppResult<Unit>

    fun deoptimize(target: Executable): AppResult<Unit>

    fun isHooked(target: Executable): Boolean

    /**
     * Synchronizes Java-side `declaringClass` and `accessFlags` metadata on an LSPlant backup
     * mirror from its original [target] mirror so Java reflection consumers see consistent metadata.
     */
    fun syncBackupMetadata(backup: Executable, target: Executable) = Unit
}
