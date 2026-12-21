package com.modlab.sandbox.engine.sandbox.process

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestActivityOrientationPatcher
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import java.util.concurrent.ConcurrentHashMap

enum class StubComponentType {
    ACTIVITY,
    SERVICE,
    PROVIDER,
}

data class StubIntentEnvelope(
    val slotIndex: Int,
    val componentType: StubComponentType,
    val hostPackageName: String,
    val stubClassName: String,
    val targetPackageName: String,
    val targetClassName: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val action: String? = null,
    val flags: Int = 0,
)

data class UnwrappedStubIntent(val targetIntent: Intent, val envelope: StubIntentEnvelope)

data class ProviderAuthorityMapping(
    val slotIndex: Int,
    val guestAuthority: String,
    val stubAuthority: String,
    val stubProviderClassName: String,
)

/**
 * Abstraction over Android [Intent] parcel/extra manipulation so [StubIntentRewriter] is 100% JVM-testable.
 */
interface IntentCarrierBridge {
    fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent

    fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent?

    fun readTargetComponent(intent: Intent): Pair<String, String>?

    fun readAction(intent: Intent): String?

    fun readFlags(intent: Intent): Int
}

/**
 * Safely rewrites guest Activity / Service [Intent]s and ContentProvider authorities to and from
 * the 16 pre-declared stub components (`StubActivity$PN`, `StubTranslucentActivity$PN`,
 * `StubService$PN`, `StubContentProvider$PN`).
 */
class StubIntentRewriter(
    private val hostPackageName: String,
    private val carrier: IntentCarrierBridge = AndroidIntentCarrierBridge,
) {
    private val guestToStubAuthority = ConcurrentHashMap<String, ProviderAuthorityMapping>()
    private val stubToGuestAuthority = ConcurrentHashMap<String, String>()

    fun rewriteActivityIntent(
        targetIntent: Intent,
        slotIndex: Int,
        targetPackageName: String? = null,
        targetClassName: String? = null,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        isTranslucent: Boolean = false,
        screenOrientation: Int = VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
        stripOuterSingleTop: Boolean = false,
        stripOuterReorderToFront: Boolean = false,
        stripOuterNewTask: Boolean = false,
    ): AppResult<Intent> = rewriteComponentIntent(
        targetIntent = targetIntent,
        slotIndex = slotIndex,
        componentType = StubComponentType.ACTIVITY,
        targetPackageName = targetPackageName,
        targetClassName = targetClassName,
        userId = userId,
        isTranslucent = isTranslucent,
        screenOrientation = screenOrientation,
        stripOuterSingleTop = stripOuterSingleTop,
        stripOuterReorderToFront = stripOuterReorderToFront,
        stripOuterNewTask = stripOuterNewTask,
    )

    fun rewriteServiceIntent(
        targetIntent: Intent,
        slotIndex: Int,
        targetPackageName: String? = null,
        targetClassName: String? = null,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<Intent> = rewriteComponentIntent(
        targetIntent = targetIntent,
        slotIndex = slotIndex,
        componentType = StubComponentType.SERVICE,
        targetPackageName = targetPackageName,
        targetClassName = targetClassName,
        userId = userId,
        isTranslucent = false,
    )

    fun unwrapStubIntent(stubIntent: Intent): AppResult<UnwrappedStubIntent> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = "StubIntentRewriter",
                methodName = "unwrapStubIntent",
                code = CODE_UNWRAP_FAILED,
                message = "Failed to unwrap stub intent: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val unwrapped = carrier.unwrapFromStubIntent(stubIntent)
            ?: throw IllegalArgumentException("Intent does not contain ModLab stub envelope metadata")
        require(StubComponentNames.isValidSlotIndex(unwrapped.envelope.slotIndex)) {
            "Unwrapped stub slotIndex ${unwrapped.envelope.slotIndex} is invalid"
        }
        unwrapped
    }

    fun registerProviderAuthority(guestAuthority: String, slotIndex: Int): AppResult<ProviderAuthorityMapping> {
        val slotResult = StubComponentNames.validateSlotIndex(slotIndex)
        if (slotResult is AppResult.Failure) return slotResult
        if (guestAuthority.isBlank()) {
            return AppResult.Failure(
                EngineError.Binder(
                    serviceName = "StubIntentRewriter",
                    methodName = "registerProviderAuthority",
                    code = CODE_INVALID_AUTHORITY,
                    message = "Guest ContentProvider authority must not be blank",
                ),
            )
        }
        val mapping = ProviderAuthorityMapping(
            slotIndex = slotIndex,
            guestAuthority = guestAuthority,
            stubAuthority = StubComponentNames.stubProviderAuthority(hostPackageName, slotIndex),
            stubProviderClassName = StubComponentNames.stubProviderClassName(slotIndex),
        )
        guestToStubAuthority[guestAuthority] = mapping
        stubToGuestAuthority[mapping.stubAuthority] = guestAuthority
        return AppResult.Success(mapping)
    }

    fun resolveStubAuthority(guestAuthority: String): ProviderAuthorityMapping? = guestToStubAuthority[guestAuthority]

    fun resolveGuestAuthority(stubAuthority: String): String? = stubToGuestAuthority[stubAuthority]

    fun clearAuthoritiesForSlot(slotIndex: Int) {
        val removed = guestToStubAuthority.entries.filter { it.value.slotIndex == slotIndex }
        removed.forEach { (guest, mapping) ->
            guestToStubAuthority.remove(guest)
            stubToGuestAuthority.remove(mapping.stubAuthority)
        }
    }

    fun currentAuthorityMappings(): Map<String, String> =
        guestToStubAuthority.mapValues { (_, mapping) -> mapping.stubAuthority }

    private fun rewriteComponentIntent(
        targetIntent: Intent,
        slotIndex: Int,
        componentType: StubComponentType,
        targetPackageName: String?,
        targetClassName: String?,
        userId: Int,
        isTranslucent: Boolean = false,
        screenOrientation: Int = VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
        stripOuterSingleTop: Boolean = false,
        stripOuterReorderToFront: Boolean = false,
        stripOuterNewTask: Boolean = false,
    ): AppResult<Intent> {
        val componentPair = carrier.readTargetComponent(targetIntent)
        val resolvedPkg = targetPackageName ?: componentPair?.first.orEmpty()
        val resolvedClass = targetClassName ?: componentPair?.second.orEmpty()
        val validationError = validateRewriteInputs(slotIndex, resolvedPkg, resolvedClass, userId)
        if (validationError != null) return AppResult.Failure(validationError)

        val stubClass = resolveStubClassName(
            componentType = componentType,
            slotIndex = slotIndex,
            isTranslucent = isTranslucent,
            screenOrientation = screenOrientation,
            targetClassName = resolvedClass,
        )
        val rawFlags = carrier.readFlags(targetIntent)
        var outerFlags = rawFlags
        if (stripOuterSingleTop) {
            outerFlags = outerFlags and Intent.FLAG_ACTIVITY_SINGLE_TOP.inv()
        }
        if (stripOuterReorderToFront) {
            // A guest activity that differs from the current slot top must create a new stub record.
            // FLAG_ACTIVITY_REORDER_TO_FRONT would otherwise bring the shared StubActivity back to
            // the front and the requested guest activity would never launch.
            outerFlags = outerFlags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT.inv()
        }
        if (stripOuterNewTask) {
            outerFlags = outerFlags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()
        }
        val envelope = StubIntentEnvelope(
            slotIndex = slotIndex,
            componentType = componentType,
            hostPackageName = hostPackageName,
            stubClassName = stubClass,
            targetPackageName = resolvedPkg,
            targetClassName = resolvedClass,
            userId = userId,
            action = carrier.readAction(targetIntent),
            flags = outerFlags,
        )
        return runCatchingResult(
            errorMapper = { cause ->
                EngineError.Binder(
                    serviceName = "StubIntentRewriter",
                    methodName = "rewriteComponentIntent",
                    code = CODE_REWRITE_FAILED,
                    message = "Failed to wrap $resolvedPkg/$resolvedClass into $stubClass",
                    cause = cause,
                )
            },
        ) {
            carrier.wrapIntoStubIntent(targetIntent, envelope)
        }
    }

    private fun resolveStubClassName(
        componentType: StubComponentType,
        slotIndex: Int,
        isTranslucent: Boolean,
        screenOrientation: Int = VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
        targetClassName: String = "",
    ): String = when (componentType) {
        StubComponentType.ACTIVITY -> {
            val lane = StubComponentNames.activityLaneForTarget(targetClassName)
            when {
                isTranslucent -> StubComponentNames.stubTranslucentActivityClassName(slotIndex, lane)

                GuestActivityOrientationPatcher.isLandscapeOrientation(screenOrientation) ->
                    StubComponentNames.stubLandscapeActivityClassName(slotIndex, lane)

                else -> StubComponentNames.stubActivityClassName(slotIndex, lane)
            }
        }

        StubComponentType.SERVICE -> StubComponentNames.stubServiceClassName(slotIndex)

        StubComponentType.PROVIDER -> StubComponentNames.stubProviderClassName(slotIndex)
    }

    private fun validateRewriteInputs(
        slotIndex: Int,
        packageName: String,
        className: String,
        userId: Int,
    ): com.modlab.sandbox.core.error.ModLabError? = when {
        !StubComponentNames.isValidSlotIndex(slotIndex) -> EngineError.Process(
            slotIndex = slotIndex,
            packageName = packageName,
            code = StubComponentNames.CODE_INVALID_SLOT,
            message = "Slot index $slotIndex out of valid range 0..${StubComponentNames.MAX_SLOT_INDEX}",
        )

        SandboxPathLayout.validatePackageName(packageName) != null ->
            SandboxPathLayout.validatePackageName(packageName)

        className.isBlank() -> EngineError.Binder(
            serviceName = "StubIntentRewriter",
            methodName = "rewriteComponentIntent",
            code = CODE_MISSING_TARGET_COMPONENT,
            message = "Target component className must not be blank for package '$packageName'",
        )

        SandboxPathLayout.validateUserId(userId) != null -> SandboxPathLayout.validateUserId(userId)

        else -> null
    }

    companion object {
        const val EXTRA_SLOT_INDEX = "com.modlab.sandbox.extra.SLOT_INDEX"
        const val EXTRA_COMPONENT_TYPE = "com.modlab.sandbox.extra.COMPONENT_TYPE"
        const val EXTRA_HOST_PACKAGE = "com.modlab.sandbox.extra.HOST_PACKAGE"
        const val EXTRA_STUB_CLASS = "com.modlab.sandbox.extra.STUB_CLASS"
        const val EXTRA_TARGET_PACKAGE = "com.modlab.sandbox.extra.TARGET_PACKAGE"
        const val EXTRA_TARGET_CLASS = "com.modlab.sandbox.extra.TARGET_CLASS"
        const val EXTRA_USER_ID = "com.modlab.sandbox.extra.USER_ID"
        const val EXTRA_TARGET_ACTION = "com.modlab.sandbox.extra.TARGET_ACTION"
        const val EXTRA_TARGET_DATA_URI = "com.modlab.sandbox.extra.TARGET_DATA_URI"
        const val EXTRA_TARGET_MIME_TYPE = "com.modlab.sandbox.extra.TARGET_MIME_TYPE"
        const val EXTRA_TARGET_CATEGORIES = "com.modlab.sandbox.extra.TARGET_CATEGORIES"
        const val EXTRA_TARGET_FLAGS = "com.modlab.sandbox.extra.TARGET_FLAGS"
        const val EXTRA_TARGET_EXTRAS_BYTES = "com.modlab.sandbox.extra.TARGET_EXTRAS_BYTES"
        const val EXTRA_TARGET_EXTRAS_BUNDLE = "com.modlab.sandbox.extra.TARGET_EXTRAS_BUNDLE"

        const val CODE_REWRITE_FAILED = "ENG_BINDER_STUB_REWRITE"
        const val CODE_UNWRAP_FAILED = "ENG_BINDER_STUB_UNWRAP"
        const val CODE_INVALID_AUTHORITY = "ENG_BINDER_STUB_AUTH"
        const val CODE_MISSING_TARGET_COMPONENT = "ENG_BINDER_STUB_TARGET"
    }
}
