package com.modlab.sandbox.engine.sandbox.bootstrap

import android.os.Build
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult

/**
 * Aligns Android 15+ process-level `AppCompatCallbacks` Edge-to-Edge compatibility change IDs
 * with the sandboxed guest's own `targetSdkVersion` so `targetSdk <= 34` guests are not forced
 * into `ENFORCE_EDGE_TO_EDGE` by ModLab host's `targetSdk = 35`.
 */
object GuestCompatChangesPatcher {
    const val CHANGE_ENFORCE_EDGE_TO_EDGE: Long = 309578419L
    const val CHANGE_DISABLE_OPT_OUT_EDGE_TO_EDGE: Long = 377864165L
    private const val EDGE_TO_EDGE_TARGET_SDK: Int = 35
    private const val DISABLE_OPT_OUT_TARGET_SDK: Int = 36
    private const val TAG = "ModLab:GuestCompatChanges"

    enum class Status {
        SKIPPED_PRE_API35,
        SKIPPED_INVALID_TARGET_SDK,
        SKIPPED_NO_CHANGES_NEEDED,
        APPLIED,
        FAILED,
    }

    data class CompatAlignmentResult(
        val status: Status,
        val methodUsed: String,
        val disabledCount: Int,
        val enforceEdgeToEdgeEnabled: Boolean?,
    )

    interface CompatChangesBridge {
        fun readCurrentCallbacks(): Any?

        fun readDisabledChanges(callbacks: Any?): LongArray?

        fun readLoggableChanges(callbacks: Any?): LongArray?

        fun installTwoArg(disabled: LongArray, loggable: LongArray): Boolean

        fun installOneArg(disabled: LongArray): Boolean

        fun overwriteLiveDisabledChanges(callbacks: Any?, disabled: LongArray): Boolean

        fun syncBoundApplicationDisabledChanges(disabled: LongArray): Boolean

        fun isChangeEnabled(changeId: Long): Boolean?
    }

    fun alignForGuestTargetSdk(
        guestTargetSdk: Int,
        logger: ModLabLogger = NoOpModLabLogger,
        sdkInt: Int = Build.VERSION.SDK_INT,
        bridge: CompatChangesBridge = ReflectiveCompatChangesBridge(),
    ): CompatAlignmentResult = when {
        sdkInt < Build.VERSION_CODES.VANILLA_ICE_CREAM -> CompatAlignmentResult(
            status = Status.SKIPPED_PRE_API35,
            methodUsed = "none",
            disabledCount = 0,
            enforceEdgeToEdgeEnabled = null,
        )

        guestTargetSdk <= 0 -> CompatAlignmentResult(
            status = Status.SKIPPED_INVALID_TARGET_SDK,
            methodUsed = "none",
            disabledCount = 0,
            enforceEdgeToEdgeEnabled = null,
        )

        else -> applyForValidTargetSdk(guestTargetSdk, logger, bridge)
    }

    private fun applyForValidTargetSdk(
        guestTargetSdk: Int,
        logger: ModLabLogger,
        bridge: CompatChangesBridge,
    ): CompatAlignmentResult {
        val additions = requiredDisabledChangeIds(guestTargetSdk)
        if (additions.isEmpty()) {
            val enabled = bridge.isChangeEnabled(CHANGE_ENFORCE_EDGE_TO_EDGE)
            logger.i(
                TAG,
                "Guest compat changes already aligned; no disabled IDs added",
                mapOf(
                    "guestTargetSdk" to guestTargetSdk.toString(),
                    "enforceEdgeToEdgeEnabled" to (enabled?.toString() ?: "unknown"),
                ),
            )
            return CompatAlignmentResult(Status.SKIPPED_NO_CHANGES_NEEDED, "none", 0, enabled)
        }
        val callbacks = bridge.readCurrentCallbacks()
        val mergedDisabled = mergeDisabledChanges(bridge.readDisabledChanges(callbacks), additions)
        val safeLoggable = (bridge.readLoggableChanges(callbacks) ?: LongArray(0))
            .distinct()
            .sorted()
            .toLongArray()
        val methodUsed = installWithFallback(callbacks, mergedDisabled, safeLoggable, bridge)
        if (methodUsed != null) {
            bridge.syncBoundApplicationDisabledChanges(mergedDisabled)
        }
        val enforceEnabled = bridge.isChangeEnabled(CHANGE_ENFORCE_EDGE_TO_EDGE)
        val status = if (methodUsed != null) Status.APPLIED else Status.FAILED
        logResult(status, guestTargetSdk, methodUsed ?: "none", mergedDisabled.size, enforceEnabled, logger)
        return CompatAlignmentResult(status, methodUsed ?: "none", mergedDisabled.size, enforceEnabled)
    }

    private fun installWithFallback(
        callbacks: Any?,
        mergedDisabled: LongArray,
        safeLoggable: LongArray,
        bridge: CompatChangesBridge,
    ): String? = when {
        bridge.installTwoArg(mergedDisabled, safeLoggable) -> METHOD_INSTALL_TWO_ARG
        bridge.installOneArg(mergedDisabled) -> METHOD_INSTALL_ONE_ARG
        bridge.overwriteLiveDisabledChanges(callbacks, mergedDisabled) -> METHOD_FIELD_OVERWRITE
        else -> null
    }

    private fun logResult(
        status: Status,
        guestTargetSdk: Int,
        methodUsed: String,
        disabledCount: Int,
        enforceEnabled: Boolean?,
        logger: ModLabLogger,
    ) {
        val fields = mapOf(
            "guestTargetSdk" to guestTargetSdk.toString(),
            "method" to methodUsed,
            "disabledCount" to disabledCount.toString(),
            "enforceEdgeToEdgeEnabled" to (enforceEnabled?.toString() ?: "unknown"),
        )
        if (status == Status.APPLIED) {
            logger.i(TAG, "Aligned AppCompatCallbacks for guest targetSdk", fields)
        } else {
            logger.w(TAG, "Failed to align AppCompatCallbacks for guest targetSdk", fields)
        }
    }

    internal fun requiredDisabledChangeIds(guestTargetSdk: Int): LongArray = when {
        guestTargetSdk <= 0 -> LongArray(0)

        guestTargetSdk in 1 until EDGE_TO_EDGE_TARGET_SDK -> longArrayOf(
            CHANGE_ENFORCE_EDGE_TO_EDGE,
            CHANGE_DISABLE_OPT_OUT_EDGE_TO_EDGE,
        )

        guestTargetSdk == EDGE_TO_EDGE_TARGET_SDK -> longArrayOf(CHANGE_DISABLE_OPT_OUT_EDGE_TO_EDGE)

        guestTargetSdk >= DISABLE_OPT_OUT_TARGET_SDK -> LongArray(0)

        else -> LongArray(0)
    }

    internal fun mergeDisabledChanges(existing: LongArray?, additions: LongArray): LongArray {
        val combined = HashSet<Long>((existing?.size ?: 0) + additions.size)
        existing?.forEach { combined.add(it) }
        additions.forEach { combined.add(it) }
        return combined.sorted().toLongArray()
    }

    internal class ReflectiveCompatChangesBridge(private val reflector: HiddenApiReflector = HiddenApiReflector()) :
        CompatChangesBridge {
        override fun readCurrentCallbacks(): Any? {
            val compatClass = findClass(COMPATIBILITY_CLASS) ?: return null
            val field = (reflector.findField(compatClass, FIELD_CALLBACKS) as? AppResult.Success)?.data ?: return null
            return (reflector.getFieldValue(field, null) as? AppResult.Success)?.data
        }

        override fun readDisabledChanges(callbacks: Any?): LongArray? =
            readLongArrayField(callbacks, FIELD_DISABLED_CHANGES)
                ?: readLongArrayField(readBoundApplication(), FIELD_BOUND_DISABLED_CHANGES)

        override fun readLoggableChanges(callbacks: Any?): LongArray? =
            readLongArrayField(callbacks, FIELD_LOGGABLE_CHANGES)
                ?: readLongArrayField(readBoundApplication(), FIELD_BOUND_LOGGABLE_CHANGES)

        override fun installTwoArg(disabled: LongArray, loggable: LongArray): Boolean {
            val clazz = findClass(APP_COMPAT_CALLBACKS_CLASS) ?: return false
            val method = (
                reflector.findMethod(
                    clazz,
                    METHOD_INSTALL,
                    LongArray::class.java,
                    LongArray::class.java,
                ) as? AppResult.Success
                )?.data ?: return false
            return reflector.invokeMethod(method, null, disabled, loggable) is AppResult.Success
        }

        override fun installOneArg(disabled: LongArray): Boolean {
            val clazz = findClass(APP_COMPAT_CALLBACKS_CLASS) ?: return false
            val method = (
                reflector.findMethod(clazz, METHOD_INSTALL, LongArray::class.java) as? AppResult.Success
                )?.data ?: return false
            return reflector.invokeMethod(method, null, disabled) is AppResult.Success
        }

        override fun overwriteLiveDisabledChanges(callbacks: Any?, disabled: LongArray): Boolean {
            val target = callbacks ?: return false
            val field = (reflector.findField(target.javaClass, FIELD_DISABLED_CHANGES) as? AppResult.Success)?.data
                ?: return false
            return reflector.setFieldValue(field, target, disabled) is AppResult.Success
        }

        override fun syncBoundApplicationDisabledChanges(disabled: LongArray): Boolean {
            val bound = readBoundApplication() ?: return false
            val field = (reflector.findField(bound.javaClass, FIELD_BOUND_DISABLED_CHANGES) as? AppResult.Success)?.data
                ?: return false
            return reflector.setFieldValue(field, bound, disabled) is AppResult.Success
        }

        override fun isChangeEnabled(changeId: Long): Boolean? {
            val compatClass = findClass(COMPATIBILITY_CLASS) ?: return null
            val method = (
                reflector.findMethod(compatClass, METHOD_IS_CHANGE_ENABLED, Long::class.javaPrimitiveType!!)
                    as? AppResult.Success
                )?.data ?: return null
            return (reflector.invokeMethod(method, null, changeId) as? AppResult.Success)?.data as? Boolean
        }

        private fun readBoundApplication(): Any? {
            val atClass = findClass(ACTIVITY_THREAD_CLASS) ?: return null
            val currentMethod = (reflector.findMethod(atClass, METHOD_CURRENT_ACTIVITY_THREAD) as? AppResult.Success)
                ?.data
            val field = (reflector.findField(atClass, FIELD_BOUND_APPLICATION) as? AppResult.Success)?.data
            val atInstance = currentMethod?.let {
                (reflector.invokeMethod(it, null) as? AppResult.Success)?.data
            }
            return if (atInstance != null && field != null) {
                (reflector.getFieldValue(field, atInstance) as? AppResult.Success)?.data
            } else {
                null
            }
        }

        private fun readLongArrayField(target: Any?, fieldName: String): LongArray? {
            val receiver = target ?: return null
            val field = (reflector.findField(receiver.javaClass, fieldName) as? AppResult.Success)?.data ?: return null
            return (reflector.getFieldValue(field, receiver) as? AppResult.Success)?.data as? LongArray
        }

        private fun findClass(name: String): Class<*>? = (reflector.findClass(name) as? AppResult.Success)?.data
    }

    private const val METHOD_INSTALL_TWO_ARG = "install(long[],long[])"
    private const val METHOD_INSTALL_ONE_ARG = "install(long[])"
    private const val METHOD_FIELD_OVERWRITE = "field:mDisabledChanges"
    private const val COMPATIBILITY_CLASS = "android.compat.Compatibility"
    private const val APP_COMPAT_CALLBACKS_CLASS = "android.app.AppCompatCallbacks"
    private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
    private const val FIELD_CALLBACKS = "sCallbacks"
    private const val FIELD_DISABLED_CHANGES = "mDisabledChanges"
    private const val FIELD_LOGGABLE_CHANGES = "mLoggableChanges"
    private const val FIELD_BOUND_APPLICATION = "mBoundApplication"
    private const val FIELD_BOUND_DISABLED_CHANGES = "disabledCompatChanges"
    private const val FIELD_BOUND_LOGGABLE_CHANGES = "loggableCompatChanges"
    private const val METHOD_INSTALL = "install"
    private const val METHOD_IS_CHANGE_ENABLED = "isChangeEnabled"
    private const val METHOD_CURRENT_ACTIVITY_THREAD = "currentActivityThread"
}
