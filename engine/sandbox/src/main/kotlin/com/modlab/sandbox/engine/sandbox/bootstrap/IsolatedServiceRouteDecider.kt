package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent
import android.content.pm.ServiceInfo
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.process.AndroidIsolatedIntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.IsolatedIntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.IsolatedLaunchSpec
import com.modlab.sandbox.engine.sandbox.process.IsolatedSlotLauncher
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.sandbox.process.isValidIsolatedSlotIndex
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Decision result for routing a guest `<service>` declared with `android:isolatedProcess="true"`.
 */
internal sealed interface IsolatedRouteDecision {
    data object NotIsolated : IsolatedRouteDecision

    data class RealIsolatedSlot(val slotIndex: Int, val spec: IsolatedLaunchSpec) : IsolatedRouteDecision

    data class FallbackSimulated(val reason: String) : IsolatedRouteDecision
}

/**
 * 100% generic router deciding whether a guest `android:isolatedProcess="true"` service should
 * run inside a genuine kernel `isolated_app` stub slot (`StubIsolatedService$I0..I3`) or
 * transparently fall back to the normal `:p0..:p15` slot + `isolated_deny_policy` path.
 *
 * Host-cloned packages with world-readable `/data/app/.../base.apk` (and safe native library
 * directory) route to genuine `StubIsolatedService$I<k>` slots. SAF-only locally imported APKs
 * without world-readable `/data/app/...` paths transparently fall back to simulated isolation so
 * multi-split APKs and native libraries keep working without creating `InMemoryDexClassLoader`
 * artifacts or requiring disk writes prohibited by `u:r:isolated_app`.
 */
internal class IsolatedServiceRouteDecider(
    private val request: GuestBootstrapRequest,
    private val controlChannel: GuestControlChannel? = null,
    private val carrier: IsolatedIntentCarrierBridge = AndroidIsolatedIntentCarrierBridge,
    private val isFileReadable: (String) -> Boolean = { path -> File(path).let { it.isFile && it.canRead() } },
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    private val isolatedSlotCache = ConcurrentHashMap<IsolatedRouteKey, Int>()

    fun evaluate(
        targetPackageName: String,
        targetClassName: String,
        targetProcessName: String,
        serviceFlags: Int,
    ): IsolatedRouteDecision {
        if ((serviceFlags and ServiceInfo.FLAG_ISOLATED_PROCESS) == 0) {
            return IsolatedRouteDecision.NotIsolated
        }
        val fallbackReason = checkRealIsolatedEligibility(targetPackageName)
        return if (fallbackReason != null) {
            logger.i(
                TAG,
                "Falling back to simulated isolated slot",
                mapOf(
                    "packageName" to targetPackageName,
                    "service" to targetClassName,
                    "reason" to fallbackReason,
                ),
            )
            IsolatedRouteDecision.FallbackSimulated(fallbackReason)
        } else {
            val normalizedProcess = ProcessSlotPool.normalizeProcessName(targetPackageName, targetProcessName)
            val slotIndex = resolveIsolatedSlot(targetPackageName, normalizedProcess)
            if (slotIndex == null) {
                IsolatedRouteDecision.FallbackSimulated(REASON_SLOT_UNAVAILABLE)
            } else {
                IsolatedRouteDecision.RealIsolatedSlot(
                    slotIndex = slotIndex,
                    spec = buildLaunchSpec(slotIndex, targetClassName, normalizedProcess),
                )
            }
        }
    }

    fun tryRewriteIsolatedService(
        intent: Intent,
        targetPackageName: String,
        targetClassName: String,
        targetProcessName: String,
        serviceFlags: Int,
    ): Intent? {
        val decision = evaluate(targetPackageName, targetClassName, targetProcessName, serviceFlags)
        if (decision !is IsolatedRouteDecision.RealIsolatedSlot) return null
        logger.i(
            TAG,
            "Routing guest isolatedProcess service to genuine isolated stub",
            mapOf(
                "packageName" to targetPackageName,
                "service" to targetClassName,
                "processName" to decision.spec.processName,
                "isoSlot" to decision.slotIndex.toString(),
            ),
        )
        return IsolatedSlotLauncher.wrapServiceIntent(intent, decision.spec, carrier)
    }

    fun tryRewriteStopIsolatedService(
        intent: Intent,
        targetPackageName: String,
        targetClassName: String,
        targetProcessName: String,
        serviceFlags: Int,
    ): Intent? {
        if ((serviceFlags and ServiceInfo.FLAG_ISOLATED_PROCESS) == 0) return null
        val normalizedProcess = ProcessSlotPool.normalizeProcessName(targetPackageName, targetProcessName)
        val key = IsolatedRouteKey(targetPackageName, normalizedProcess, request.packageRecord.userId)
        val cachedSlot = isolatedSlotCache[key] ?: return null
        val spec = buildLaunchSpec(cachedSlot, targetClassName, normalizedProcess)
        return IsolatedSlotLauncher.wrapServiceIntent(intent, spec, carrier)
    }

    private fun checkRealIsolatedEligibility(targetPackageName: String): String? = when {
        targetPackageName != request.packageRecord.packageName -> REASON_CROSS_PACKAGE_UNSUPPORTED

        request.realInstallSourceDir.isBlank() || !isFileReadable(request.realInstallSourceDir) ->
            REASON_SAF_NO_WORLD_READABLE_APK

        request.realInstallNativeLibDirSafe == false -> REASON_UNSAFE_REAL_NATIVE_LIB_DIR

        request.realInstallSplitDirs.any { it.isNotBlank() && !isFileReadable(it) } -> REASON_UNREADABLE_SPLIT_APK

        else -> null
    }

    private fun resolveIsolatedSlot(packageName: String, normalizedProcess: String): Int? {
        val userId = request.packageRecord.userId
        val key = IsolatedRouteKey(packageName, normalizedProcess, userId)
        isolatedSlotCache[key]?.let { return it }
        val channel = controlChannel ?: return null
        return when (val resolved = channel.resolveComponentSlot(packageName, normalizedProcess, userId, true)) {
            is AppResult.Success -> {
                val payload = resolved.data
                if (payload.isIsolatedSlot && StubComponentNames.isValidIsolatedSlotIndex(payload.slotIndex)) {
                    isolatedSlotCache[key] = payload.slotIndex
                    payload.slotIndex
                } else {
                    null
                }
            }

            is AppResult.Failure -> {
                logger.w(
                    TAG,
                    "Failed to acquire real isolated slot; falling back to simulated isolated slot",
                    mapOf(
                        "packageName" to packageName,
                        "processName" to normalizedProcess,
                        "code" to resolved.error.code,
                    ),
                )
                null
            }
        }
    }

    private fun buildLaunchSpec(
        slotIndex: Int,
        serviceClassName: String,
        normalizedProcess: String,
    ): IsolatedLaunchSpec {
        val record = request.packageRecord
        return IsolatedLaunchSpec(
            slotIndex = slotIndex,
            hostPackageName = request.hostPackageName,
            packageName = record.packageName,
            serviceClassName = serviceClassName,
            processName = normalizedProcess,
            apkPath = request.realInstallSourceDir,
            splitApkPaths = request.realInstallSplitDirs.filter { it.isNotBlank() },
            nativeLibDir = request.realInstallNativeLibDir,
            applicationClassName = record.applicationClassName,
            targetSdkVersion = record.targetSdkVersion,
            minSdkVersion = record.minSdkVersion,
            appFlags = record.flags,
            theme = record.theme,
        )
    }

    private data class IsolatedRouteKey(val packageName: String, val processName: String, val userId: Int)

    companion object {
        private const val TAG = "IsolatedRouteDecider"
        const val REASON_CROSS_PACKAGE_UNSUPPORTED = "cross_package_isolated_service"
        const val REASON_SAF_NO_WORLD_READABLE_APK = "no_world_readable_real_apk"
        const val REASON_UNSAFE_REAL_NATIVE_LIB_DIR = "unsafe_real_native_lib_dir"
        const val REASON_UNREADABLE_SPLIT_APK = "unreadable_split_apk"
        const val REASON_SLOT_UNAVAILABLE = "isolated_slot_unavailable"
    }
}
