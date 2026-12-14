package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError

/**
 * Metadata embedded into async-signal-safe C++ native crash dumps under `<sandboxRoot>/logs/`.
 */
data class NativeCrashRecorderConfig(
    val logsDir: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val userId: Int,
    val slotIndex: Int,
    val processName: String,
)

/**
 * JNI bridge for the C++20 async-signal-safe native crash signal recorder in `libmodlab_io.so`.
 */
object NativeCrashRecorderBridge {
    private val loadResult: Result<Unit> by lazy {
        runCatching { System.loadLibrary("modlab_io") }
    }

    fun install(config: NativeCrashRecorderConfig): AppResult<Unit> = when {
        config.logsDir.isBlank() -> AppResult.Failure(
            EngineError.NativeIo(
                operation = "installNativeCrashRecorder",
                nativeErrorCode = NativeIoStatusCode.ERR_INVALID_ARGUMENT,
                code = CODE_INVALID_CONFIG,
                message = "Native crash recorder logsDir must not be blank",
            ),
        )

        loadResult.isFailure -> AppResult.Failure(
            EngineError.NativeIo(
                operation = "loadLibrary(modlab_io)",
                nativeErrorCode = NativeIoStatusCode.ERR_LIBRARY_NOT_LOADED,
                code = CODE_LIB_NOT_LOADED,
                message = "Failed to load libmodlab_io.so: ${loadResult.exceptionOrNull()?.message}",
                cause = loadResult.exceptionOrNull(),
            ),
        )

        else -> invokeInstall(config)
    }

    private fun invokeInstall(config: NativeCrashRecorderConfig): AppResult<Unit> {
        val rc = nativeInstallCrashHandler(
            logsDir = config.logsDir,
            packageName = config.packageName,
            versionName = config.versionName,
            versionCode = config.versionCode,
            userId = config.userId,
            slotIndex = config.slotIndex,
            processName = config.processName,
        )
        return if (rc == 0) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(
                EngineError.NativeIo(
                    operation = "installNativeCrashRecorder",
                    nativeErrorCode = rc,
                    code = CODE_INSTALL_FAILED,
                    message = "Native crash recorder install failed with code=$rc",
                    context = mapOf("logsDir" to config.logsDir),
                ),
            )
        }
    }

    fun isInstalled(): Boolean = loadResult.isSuccess && nativeIsCrashHandlerInstalled()

    private external fun nativeInstallCrashHandler(
        logsDir: String,
        packageName: String,
        versionName: String,
        versionCode: Long,
        userId: Int,
        slotIndex: Int,
        processName: String,
    ): Int

    private external fun nativeIsCrashHandlerInstalled(): Boolean

    private const val CODE_INVALID_CONFIG = "ENG_IO_CRASH_CFG"
    private const val CODE_LIB_NOT_LOADED = "ENG_IO_CRASH_LOAD"
    private const val CODE_INSTALL_FAILED = "ENG_IO_CRASH_INSTALL"
}
