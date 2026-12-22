package com.modlab.sandbox.engine.sandbox.ipc

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.bootstrap.XposedServiceHandshakeInjector
import io.github.libxposed.service.IXposedService

/**
 * Host-process client that delivers ModLab's [IXposedService] API 102 binder directly to a
 * host-installed module's exported `XposedProvider` via `ContentResolver.call("SendBinder")`.
 *
 * Eliminates the need to clone host-installed module managers into the sandbox while degrading
 * gracefully if a module does not export an `XposedProvider` or denies external callers.
 */
class HostXposedServiceHandshakeClient(
    private val hostPackageInstalledChecker: (String) -> Boolean,
    private val providerAuthorityResolver: (String) -> String?,
    private val serviceBinderProvider: (String) -> AppResult<IBinder>,
    private val providerCaller: (authority: String, binder: IBinder) -> Boolean,
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    constructor(
        context: Context,
        serviceBinderProvider: (String) -> AppResult<IBinder> = { modulePkg ->
            SandboxHostBridgeRegistry.activeBridge?.handleGetXposedServiceBinder(modulePkg)
                ?: AppResult.Failure(XposedServiceHostRegistry.unavailableError(modulePkg))
        },
        logger: ModLabLogger = NoOpModLabLogger,
    ) : this(
        hostPackageInstalledChecker = { pkg -> isInstalledOnHost(context.packageManager, pkg) },
        providerAuthorityResolver = { pkg -> findExportedXposedProviderAuthority(context.packageManager, pkg) },
        serviceBinderProvider = serviceBinderProvider,
        providerCaller = { authority, binder ->
            val extras = Bundle().apply { putBinder(XposedServiceHandshakeInjector.KEY_BINDER, binder) }
            context.contentResolver.call(
                Uri.parse("content://$authority"),
                IXposedService.SEND_BINDER,
                null,
                extras,
            ) != null
        },
        logger = logger,
    )

    fun isHostPackageInstalled(packageName: String): Boolean =
        packageName.isNotBlank() && hostPackageInstalledChecker(packageName)

    fun deliverBinderToHostModule(modulePackageName: String): AppResult<Boolean> {
        val authority = modulePackageName.takeIf { it.isNotBlank() }?.let(providerAuthorityResolver)
            ?: return AppResult.Success(false)
        val binder = when (val binderResult = serviceBinderProvider(modulePackageName)) {
            is AppResult.Success -> binderResult.data

            is AppResult.Failure -> {
                logger.w(
                    TAG,
                    "Host IXposedService binder unavailable for SendBinder handshake",
                    mapOf("module" to modulePackageName, "code" to binderResult.error.code),
                    binderResult.error.cause,
                )
                return AppResult.Success(false)
            }
        }
        return invokeSendBinder(modulePackageName, authority, binder)
    }

    private fun invokeSendBinder(modulePackageName: String, authority: String, binder: IBinder): AppResult<Boolean> =
        runCatching {
            val delivered = providerCaller(authority, binder)
            logger.i(
                TAG,
                "Completed host-side XposedProvider.SendBinder handshake",
                mapOf(
                    "module" to modulePackageName,
                    "authority" to authority,
                    "delivered" to delivered.toString(),
                ),
            )
            AppResult.Success(delivered)
        }.getOrElse { cause ->
            logger.w(
                TAG,
                "Host-side XposedProvider.SendBinder handshake rejected or failed",
                mapOf("module" to modulePackageName, "authority" to authority),
                cause,
            )
            AppResult.Success(false)
        }

    companion object {
        private const val TAG = "HostXposedHandshake"

        private fun isInstalledOnHost(pm: PackageManager, packageName: String): Boolean = try {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Throwable) {
            false
        }

        private fun findExportedXposedProviderAuthority(pm: PackageManager, packageName: String): String? {
            val pkgInfo = try {
                pm.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()),
                )
            } catch (_: Throwable) {
                return null
            }
            val provider = pkgInfo.providers?.firstOrNull { info ->
                info.enabled &&
                    info.exported &&
                    (
                        info.name == XposedServiceHandshakeInjector.XPOSED_PROVIDER_CLASS ||
                            info.authority?.split(';')?.any { it.endsWith(IXposedService.AUTHORITY_SUFFIX) } == true
                        )
            } ?: return null
            val authorities = provider.authority?.split(';').orEmpty().filter { it.isNotBlank() }
            return authorities.firstOrNull { it.endsWith(IXposedService.AUTHORITY_SUFFIX) }
                ?: authorities.firstOrNull()
        }
    }
}
