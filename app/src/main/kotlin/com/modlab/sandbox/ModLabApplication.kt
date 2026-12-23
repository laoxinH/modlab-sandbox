package com.modlab.sandbox

import android.app.Application
import android.content.Context
import com.modlab.sandbox.core.common.HiddenApiBridge
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.api.XposedModuleController
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestSlotRuntimeCoordinator
import com.modlab.sandbox.engine.sandbox.ipc.ProcessRole
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostBridgeRegistry
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Pure testable router separating Host UI process initialization from `:p0`..`:p15` guest slot
 * early hook installation.
 */
object ApplicationProcessRouter {
    internal val ISOLATED_HIDDEN_API_PREFIXES = arrayOf(
        "Landroid/app/ActivityThread",
        "Landroid/app/Application;",
        "Landroid/app/Service;",
        "Landroid/content/ContextWrapper;",
        "Landroid/content/res/AssetManager;",
        "Landroid/os/Process;",
    )

    fun onAttachBaseContext(
        processName: String?,
        hostPackageName: String,
        exemptHiddenApis: () -> Unit,
        exemptIsolatedHiddenApis: () -> Unit = exemptHiddenApis,
    ): ProcessRole {
        val role = ProcessRole.resolve(processName, hostPackageName)
        when (role) {
            is ProcessRole.GuestSlot -> exemptHiddenApis()
            is ProcessRole.IsolatedSlot -> exemptIsolatedHiddenApis()
            ProcessRole.HostMain, is ProcessRole.Auxiliary -> Unit
        }
        return role
    }

    fun onCreate(role: ProcessRole, onHostMain: () -> Unit, onGuestSlot: (Int) -> Unit) {
        when (role) {
            ProcessRole.HostMain -> onHostMain()
            is ProcessRole.GuestSlot -> onGuestSlot(role.slotIndex)
            is ProcessRole.IsolatedSlot -> Unit
            is ProcessRole.Auxiliary -> Unit
        }
    }
}

@HiltAndroidApp
class ModLabApplication : Application() {
    @Inject
    lateinit var hostIpcBridge: Lazy<SandboxHostIpcBridge>

    @Inject
    lateinit var guestSlotRuntimeCoordinator: Lazy<GuestSlotRuntimeCoordinator>

    @Inject
    lateinit var xposedModuleController: Lazy<XposedModuleController>

    @Inject
    lateinit var logger: ModLabLogger

    private var processRole: ProcessRole = ProcessRole.HostMain
    private var modulePackageReceiver: HostModulePackageChangeReceiver? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        processRole = ApplicationProcessRouter.onAttachBaseContext(
            processName = getProcessName(),
            hostPackageName = base.packageName,
            exemptHiddenApis = { HiddenApiBridge.exemptAll() },
            exemptIsolatedHiddenApis = {
                HiddenApiBridge.addExemptions(*ApplicationProcessRouter.ISOLATED_HIDDEN_API_PREFIXES)
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        ApplicationProcessRouter.onCreate(
            role = processRole,
            onHostMain = {
                runCatching { externalCacheDir?.mkdirs() }
                SandboxHostBridgeRegistry.activeBridge = hostIpcBridge.get()
                registerHostModulePackageReceiver()
                logger.i(TAG, "Host main process initialized and IPC bridge registered")
            },
            onGuestSlot = { slotIndex ->
                val result = guestSlotRuntimeCoordinator.get().installEarlyHooks(slotIndex)
                if (result is AppResult.Failure) {
                    logger.e(
                        TAG,
                        "Failed to install early guest slot hooks",
                        mapOf("slot" to slotIndex.toString(), "code" to result.error.code),
                        result.error.cause,
                    )
                }
            },
        )
    }

    private fun registerHostModulePackageReceiver() {
        if (modulePackageReceiver != null) return
        val receiver = HostModulePackageChangeReceiver(
            moduleControllerProvider = { xposedModuleController.get() },
            logger = logger,
        )
        runCatching {
            registerReceiver(
                receiver,
                HostModulePackageChangeReceiver.createIntentFilter(),
                RECEIVER_NOT_EXPORTED,
            )
            modulePackageReceiver = receiver
        }.onFailure { cause ->
            logger.w(TAG, "Failed to register host module package change receiver", throwable = cause)
        }
    }

    companion object {
        private const val TAG = "ModLabApplication"
    }
}
