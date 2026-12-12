package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError

object NativeIoBridge {
    private val isLoaded: Boolean by lazy {
        runCatching { System.loadLibrary("modlab_io") }.isSuccess
    }

    fun initialize(debug: Boolean): AppResult<Unit> {
        if (!isLoaded) {
            return AppResult.Failure(
                EngineError.NativeIo(
                    operation = "loadLibrary(modlab_io)",
                    message = "Failed to load native IO library",
                ),
            )
        }
        val status = nativeInit(debug)
        return if (status == 0) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(
                EngineError.NativeIo(
                    operation = "PltHookBackend.Initialize",
                    nativeErrorCode = status,
                    message = "PLT hook backend initialization failed with status=$status",
                ),
            )
        }
    }

    fun activeBackendName(): String = if (isLoaded) nativeBackendName() else "UNAVAILABLE"

    private external fun nativeInit(debug: Boolean): Int

    private external fun nativeBackendName(): String
}
