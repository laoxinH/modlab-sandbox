package com.modlab.sandbox.engine.xposed

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import java.lang.reflect.Executable
import java.lang.reflect.Method

object XposedNativeStatus {
    const val OK = 0
    const val ERR_INVALID_ARGUMENT = -1001
    const val ERR_NOT_INITIALIZED = -1002
    const val ERR_LIBART_NOT_FOUND = -1003
    const val ERR_LSPLANT_INIT_FAILED = -1004
    const val ERR_HOOK_FAILED = -1005
    const val ERR_UNHOOK_FAILED = -1006
    const val ERR_DEOPTIMIZE_FAILED = -1007
    const val ERR_UNSUPPORTED_ARCH = -1008
    const val ERR_JNI_EXCEPTION = -1009
    const val ERR_INTERNAL = -1010
}

object XposedNativeBridge : ArtHookBackend {
    private const val FRAMEWORK_PACKAGE = "com.modlab.sandbox.engine.xposed"

    private val isLoaded: Boolean by lazy {
        runCatching { System.loadLibrary("modlab_xposed") }.isSuccess
    }

    override fun isAvailable(): Boolean = isLoaded && runCatching { nativeIsLinked() }.getOrDefault(false)

    override fun initialize(): AppResult<Unit> {
        if (!isLoaded) {
            return failure(
                "loadLibrary(modlab_xposed)",
                XposedNativeStatus.ERR_INTERNAL,
                "Failed to load native library",
            )
        }
        return mapUnitStatus("LSPlant.Init", nativeInit())
    }

    override fun hook(target: Executable, hookerObject: Any, callbackMethod: Method): AppResult<Executable> {
        if (!isLoaded) {
            return failure("LSPlant.Hook", XposedNativeStatus.ERR_INTERNAL, "Native library not loaded")
        }
        val statusOut = IntArray(1) { XposedNativeStatus.ERR_INTERNAL }
        val backup = nativeHook(target, hookerObject, callbackMethod, statusOut)
        val status = statusOut[0]
        return if (status == XposedNativeStatus.OK && backup != null) {
            AppResult.Success(backup)
        } else {
            failure(
                operation = "LSPlant.Hook",
                status = status,
                detail = "Failed to hook ${target.declaringClass.name}#${target.name}",
            )
        }
    }

    override fun unhook(target: Executable): AppResult<Unit> {
        if (!isLoaded) {
            return failure("LSPlant.UnHook", XposedNativeStatus.ERR_INTERNAL, "Native library not loaded")
        }
        return mapUnitStatus("LSPlant.UnHook", nativeUnhook(target))
    }

    override fun deoptimize(target: Executable): AppResult<Unit> {
        if (!isLoaded) {
            return failure("LSPlant.Deoptimize", XposedNativeStatus.ERR_INTERNAL, "Native library not loaded")
        }
        return mapUnitStatus("LSPlant.Deoptimize", nativeDeoptimize(target))
    }

    override fun isHooked(target: Executable): Boolean =
        isLoaded && runCatching { nativeIsHooked(target) }.getOrDefault(false)

    override fun syncBackupMetadata(backup: Executable, target: Executable) {
        if (!isLoaded) return
        runCatching { nativeSyncBackupMetadata(backup, target) }
    }

    fun makeClassInheritable(targetClass: Class<*>): AppResult<Unit> {
        if (!isLoaded) {
            return failure("LSPlant.MakeClassInheritable", XposedNativeStatus.ERR_INTERNAL, "Native library not loaded")
        }
        return mapUnitStatus("LSPlant.MakeClassInheritable", nativeMakeClassInheritable(targetClass))
    }

    private fun mapUnitStatus(operation: String, status: Int): AppResult<Unit> = if (status == XposedNativeStatus.OK) {
        AppResult.Success(Unit)
    } else {
        failure(operation, status, "$operation failed with native status=$status")
    }

    private fun failure(operation: String, status: Int, detail: String): AppResult.Failure = AppResult.Failure(
        EngineError.Xposed(
            modulePackage = FRAMEWORK_PACKAGE,
            code = statusToErrorCode(status),
            message = detail,
            context = mapOf(
                "operation" to operation,
                "nativeStatus" to status.toString(),
            ),
        ),
    )

    private fun statusToErrorCode(status: Int): String = when (status) {
        XposedNativeStatus.ERR_INVALID_ARGUMENT -> "ENG_XP_NATIVE_INVALID_ARG"
        XposedNativeStatus.ERR_NOT_INITIALIZED -> "ENG_XP_NATIVE_NOT_INIT"
        XposedNativeStatus.ERR_LIBART_NOT_FOUND -> "ENG_XP_NATIVE_NO_LIBART"
        XposedNativeStatus.ERR_LSPLANT_INIT_FAILED -> "ENG_XP_NATIVE_INIT_FAIL"
        XposedNativeStatus.ERR_HOOK_FAILED -> "ENG_XP_NATIVE_HOOK_FAIL"
        XposedNativeStatus.ERR_UNHOOK_FAILED -> "ENG_XP_NATIVE_UNHOOK_FAIL"
        XposedNativeStatus.ERR_DEOPTIMIZE_FAILED -> "ENG_XP_NATIVE_DEOPT_FAIL"
        XposedNativeStatus.ERR_UNSUPPORTED_ARCH -> "ENG_XP_NATIVE_UNSUPPORTED_ARCH"
        XposedNativeStatus.ERR_JNI_EXCEPTION -> "ENG_XP_NATIVE_JNI_EX"
        else -> "ENG_XP_NATIVE_INTERNAL"
    }

    private external fun nativeIsLinked(): Boolean

    private external fun nativeInit(): Int

    private external fun nativeHook(
        targetMethod: Executable,
        hookerObject: Any,
        callbackMethod: Method,
        outStatus: IntArray,
    ): Executable?

    private external fun nativeUnhook(targetMethod: Executable): Int

    private external fun nativeDeoptimize(targetMethod: Executable): Int

    private external fun nativeIsHooked(targetMethod: Executable): Boolean

    private external fun nativeSyncBackupMetadata(backupMethod: Executable, targetMethod: Executable): Boolean

    private external fun nativeMakeClassInheritable(targetClass: Class<*>): Int
}
