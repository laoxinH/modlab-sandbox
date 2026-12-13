package com.modlab.sandbox.engine.sandbox.bootstrap

import android.os.Bundle
import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.runtime.ActivityThreadProviderLookup
import com.modlab.sandbox.engine.sandbox.runtime.GuestProviderLookup
import io.github.libxposed.service.IXposedService

/**
 * Generic Step 6 post-provider handshake injector for sandboxed `libxposed-service` (API 101/102)
 * module apps.
 *
 * Detects any virtual `ContentProvider` in the current process declaring
 * `io.github.libxposed.service.XposedProvider` or an authority ending in `.XposedService`,
 * requests the host's [IXposedService] binder over [GuestControlChannel], and delivers it via
 * `provider.call("SendBinder", null, Bundle { putBinder("binder", serviceBinder) })`.
 */
class XposedServiceHandshakeInjector(
    private val serviceBinderRequester: (packageName: String, userId: Int) -> AppResult<IBinder>,
    private val providerLookup: GuestProviderLookup = ActivityThreadProviderLookup(),
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    constructor(
        controlChannel: GuestControlChannel,
        providerLookup: GuestProviderLookup = ActivityThreadProviderLookup(),
        logger: ModLabLogger = NoOpModLabLogger,
    ) : this(
        serviceBinderRequester = controlChannel::requestXposedServiceBinder,
        providerLookup = providerLookup,
        logger = logger,
    )

    fun injectIfDeclared(request: GuestBootstrapRequest, environment: GuestEnvironment): Boolean {
        val targetAuthority = findXposedServiceProviderAuthority(
            components = environment.packageRecord.components,
            packageName = environment.packageRecord.packageName,
            processName = request.resolvedProcessName,
        ) ?: return false

        val provider = providerLookup.findInstalledProvider(targetAuthority)
        if (provider == null) {
            logger.w(
                TAG,
                "Declared XposedProvider not found among installed guest providers",
                mapOf("packageName" to request.packageRecord.packageName, "authority" to targetAuthority),
            )
            return false
        }
        return dispatchSendBinder(request, targetAuthority, provider)
    }

    private fun dispatchSendBinder(
        request: GuestBootstrapRequest,
        targetAuthority: String,
        provider: android.content.ContentProvider,
    ): Boolean = when (
        val binderResult = serviceBinderRequester(request.packageRecord.packageName, request.packageRecord.userId)
    ) {
        is AppResult.Failure -> {
            logger.w(
                TAG,
                "Failed to acquire host IXposedService binder for module handshake",
                mapOf("packageName" to request.packageRecord.packageName, "code" to binderResult.error.code),
                binderResult.error.cause,
            )
            false
        }

        is AppResult.Success -> invokeSendBinder(request, targetAuthority, provider, binderResult.data)
    }

    private fun invokeSendBinder(
        request: GuestBootstrapRequest,
        targetAuthority: String,
        provider: android.content.ContentProvider,
        binder: IBinder,
    ): Boolean {
        val extras = Bundle().apply { putBinder(KEY_BINDER, binder) }
        return runCatching {
            provider.call(IXposedService.SEND_BINDER, null, extras)
            logger.i(
                TAG,
                "Injected IXposedService API 102 binder via XposedProvider.SendBinder",
                mapOf(
                    "packageName" to request.packageRecord.packageName,
                    "authority" to targetAuthority,
                    "slot" to request.slotIndex.toString(),
                ),
            )
            true
        }.getOrElse { cause ->
            logger.w(
                TAG,
                "XposedProvider.SendBinder handshake call threw exception",
                mapOf("packageName" to request.packageRecord.packageName, "authority" to targetAuthority),
                cause,
            )
            false
        }
    }

    companion object {
        private const val TAG = "XposedSvcHandshake"
        const val XPOSED_PROVIDER_CLASS = "io.github.libxposed.service.XposedProvider"
        const val KEY_BINDER = "binder"

        fun findXposedServiceProviderAuthority(
            components: List<VirtualComponentRecord>,
            packageName: String,
            processName: String,
        ): String? {
            val expectedProcess = ProcessSlotPool.normalizeProcessName(packageName, processName)
            val provider = components.firstOrNull { comp ->
                comp.kind == VirtualComponentKind.PROVIDER &&
                    ProcessSlotPool.normalizeProcessName(packageName, comp.processName) == expectedProcess &&
                    isXposedServiceProvider(comp)
            } ?: return null
            return provider.authorities.firstOrNull { it.endsWith(IXposedService.AUTHORITY_SUFFIX) }
                ?: provider.authorities.firstOrNull()
        }

        fun hasXposedServiceProvider(components: List<VirtualComponentRecord>): Boolean =
            components.any { comp -> comp.kind == VirtualComponentKind.PROVIDER && isXposedServiceProvider(comp) }

        private fun isXposedServiceProvider(component: VirtualComponentRecord): Boolean =
            component.className == XPOSED_PROVIDER_CLASS ||
                component.authorities.any { it.endsWith(IXposedService.AUTHORITY_SUFFIX) }
    }
}
