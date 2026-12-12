package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.common.HiddenApiBridge
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.NativeIoBridge
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.nativeio.SandboxIoRuleBuilder
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.guestDirectoriesToProvision
import java.io.File

/**
 * Thin facade over [NativeIoBridge] enabling pure JVM unit tests without loading `libmodlab_io.so`.
 */
interface NativeIoEngineClient {
    fun initialize(debug: Boolean): AppResult<Unit>

    fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit>

    fun enableInterception(): AppResult<Unit>

    fun status(): NativeIoStatus
}

object DefaultNativeIoEngineClient : NativeIoEngineClient {
    override fun initialize(debug: Boolean): AppResult<Unit> = NativeIoBridge.initialize(debug)

    override fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> = NativeIoBridge.syncRules(snapshot)

    override fun enableInterception(): AppResult<Unit> = NativeIoBridge.enableInterception()

    override fun status(): NativeIoStatus = NativeIoBridge.status()
}

/**
 * Step 1 implementation: invokes [HiddenApiBridge.exemptAllResult].
 */
class DefaultHiddenApiExemptionStep : HiddenApiExemptionStep {
    override fun exemptAll(): AppResult<Unit> = HiddenApiBridge.exemptAllResult()
}

/**
 * Step 2 implementation: builds sandbox IO rules via [SandboxIoRuleBuilder] and activates
 * `PltHookBackend` via [NativeIoEngineClient].
 */
class DefaultNativeIoBootstrapStep(private val nativeIoClient: NativeIoEngineClient = DefaultNativeIoEngineClient) :
    NativeIoBootstrapStep {
    override fun initializeAndActivate(request: GuestBootstrapRequest): AppResult<NativeIoStatus> {
        val layout = SandboxPathLayout(request.sandboxRoot)
        ensureGuestDirectoriesExist(
            layout = layout,
            userId = request.packageRecord.userId,
            packageName = request.packageRecord.packageName,
            exemptPrefixes = request.exemptIoPrefixes,
        )
        val configResult = layout.toSandboxIoConfig(
            packageName = request.packageRecord.packageName,
            userId = request.packageRecord.userId,
            hostPid = request.hostPid,
            exemptPrefixes = request.exemptIoPrefixes,
        )
        return when (configResult) {
            is AppResult.Failure -> configResult
            is AppResult.Success -> buildAndApplyRules(configResult.data, request.debugNativeIo)
        }
    }

    internal fun ensureGuestDirectoriesExist(
        layout: SandboxPathLayout,
        userId: Int,
        packageName: String,
        exemptPrefixes: Set<String>,
    ) {
        runCatching {
            layout.guestDirectoriesToProvision(userId, packageName).forEach { dir ->
                File(dir).mkdirs()
            }
            val externalRoot = File(layout.externalStorageDir(userId))
            exemptPrefixes
                .mapNotNull { prefix ->
                    when {
                        prefix.startsWith(SDCARD_PREFIX) -> prefix.removePrefix(SDCARD_PREFIX)
                        prefix.startsWith(EMULATED_ZERO_PREFIX) -> prefix.removePrefix(EMULATED_ZERO_PREFIX)
                        else -> null
                    }
                }
                .filter { rel -> rel.isNotBlank() && !rel.contains("..") && !rel.startsWith("Android") }
                .distinct()
                .forEach { relativeDir -> File(externalRoot, relativeDir).mkdirs() }
        }
    }

    private fun buildAndApplyRules(
        config: com.modlab.sandbox.engine.nativeio.SandboxIoConfig,
        debug: Boolean,
    ): AppResult<NativeIoStatus> = when (val snapshotResult = SandboxIoRuleBuilder.forGuestApp(config)) {
        is AppResult.Failure -> snapshotResult
        is AppResult.Success -> activateNativeIo(snapshotResult.data, debug)
    }

    private fun activateNativeIo(snapshot: IoRuleSnapshot, debug: Boolean): AppResult<NativeIoStatus> =
        when (val initResult = nativeIoClient.initialize(debug)) {
            is AppResult.Failure -> initResult

            is AppResult.Success -> when (val syncResult = nativeIoClient.syncRules(snapshot)) {
                is AppResult.Failure -> syncResult

                is AppResult.Success -> when (val enableResult = nativeIoClient.enableInterception()) {
                    is AppResult.Failure -> enableResult
                    is AppResult.Success -> AppResult.Success(nativeIoClient.status())
                }
            }
        }

    companion object {
        private const val SDCARD_PREFIX = "/sdcard/"
        private const val EMULATED_ZERO_PREFIX = "/storage/emulated/0/"
    }
}
