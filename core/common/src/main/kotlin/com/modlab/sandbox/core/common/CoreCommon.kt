package com.modlab.sandbox.core.common

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.util.concurrent.atomic.AtomicBoolean

interface DispatcherProvider {
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
    val main: CoroutineDispatcher
}

object DefaultDispatcherProvider : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val main: CoroutineDispatcher = Dispatchers.Main
}

object HiddenApiBridge {
    private const val SERVICE_NAME = "HiddenApiBypass"
    private val allExempted = AtomicBoolean(false)

    fun exemptAll(): Boolean {
        if (allExempted.get()) return true
        val applied = HiddenApiBypass.addHiddenApiExemptions("")
        if (applied) allExempted.set(true)
        return applied
    }

    fun exemptAllResult(): AppResult<Unit> {
        if (allExempted.get()) return AppResult.Success(Unit)
        return addExemptions("").also { result ->
            if (result is AppResult.Success) allExempted.set(true)
        }
    }

    fun addExemptions(vararg signaturePrefixes: String): AppResult<Unit> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = SERVICE_NAME,
                methodName = "addHiddenApiExemptions",
                code = "ENG_BINDER_EXEMPT_001",
                message = "Failed to register hidden API exemptions",
                cause = cause,
                context = mapOf("prefixCount" to signaturePrefixes.size.toString()),
            )
        },
    ) {
        val applied = HiddenApiBypass.addHiddenApiExemptions(*signaturePrefixes)
        check(applied) { "HiddenApiBypass.addHiddenApiExemptions returned false" }
    }

    fun clearExemptions(): AppResult<Unit> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = SERVICE_NAME,
                methodName = "clearHiddenApiExemptions",
                code = "ENG_BINDER_EXEMPT_002",
                message = "Failed to clear hidden API exemptions",
                cause = cause,
            )
        },
    ) {
        val cleared = HiddenApiBypass.clearHiddenApiExemptions()
        check(cleared) { "HiddenApiBypass.clearHiddenApiExemptions returned false" }
        allExempted.set(false)
    }
}
