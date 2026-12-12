package com.modlab.sandbox.engine.sandbox.process

import android.content.ComponentName
import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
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

object AndroidIntentCarrierBridge : IntentCarrierBridge {
    override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent = Intent().apply {
        component = ComponentName(envelope.hostPackageName, envelope.stubClassName)
        flags = envelope.flags
        putExtra(StubIntentRewriter.EXTRA_TARGET_INTENT, Intent(targetIntent))
        putExtra(StubIntentRewriter.EXTRA_SLOT_INDEX, envelope.slotIndex)
        putExtra(StubIntentRewriter.EXTRA_COMPONENT_TYPE, envelope.componentType.name)
        putExtra(StubIntentRewriter.EXTRA_HOST_PACKAGE, envelope.hostPackageName)
        putExtra(StubIntentRewriter.EXTRA_STUB_CLASS, envelope.stubClassName)
        putExtra(StubIntentRewriter.EXTRA_TARGET_PACKAGE, envelope.targetPackageName)
        putExtra(StubIntentRewriter.EXTRA_TARGET_CLASS, envelope.targetClassName)
        putExtra(StubIntentRewriter.EXTRA_USER_ID, envelope.userId)
    }

    override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? {
        val targetIntent = stubIntent.getParcelableExtra(StubIntentRewriter.EXTRA_TARGET_INTENT, Intent::class.java)
        val type = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_COMPONENT_TYPE)
            ?.let { raw -> StubComponentType.entries.firstOrNull { it.name == raw } }
        val meta = readStubMetadata(stubIntent)
        return if (targetIntent == null || type == null || meta == null) {
            null
        } else {
            UnwrappedStubIntent(
                targetIntent = targetIntent,
                envelope = StubIntentEnvelope(
                    slotIndex = stubIntent.getIntExtra(StubIntentRewriter.EXTRA_SLOT_INDEX, -1),
                    componentType = type,
                    hostPackageName = meta.hostPkg,
                    stubClassName = meta.stubClass,
                    targetPackageName = meta.targetPkg,
                    targetClassName = meta.targetClass,
                    userId = stubIntent.getIntExtra(StubIntentRewriter.EXTRA_USER_ID, VirtualApp.DEFAULT_USER_ID),
                    action = targetIntent.action,
                    flags = targetIntent.flags,
                ),
            )
        }
    }

    private fun readStubMetadata(stubIntent: Intent): StubMetadataStrings? {
        val hostPkg = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_HOST_PACKAGE) ?: return null
        val stubClass = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_STUB_CLASS) ?: return null
        val targetPkg = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_PACKAGE)
        val targetClass = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_CLASS)
        return if (targetPkg == null || targetClass == null) {
            null
        } else {
            StubMetadataStrings(hostPkg, stubClass, targetPkg, targetClass)
        }
    }

    private data class StubMetadataStrings(
        val hostPkg: String,
        val stubClass: String,
        val targetPkg: String,
        val targetClass: String,
    )

    override fun readTargetComponent(intent: Intent): Pair<String, String>? {
        val component = intent.component ?: return null
        return component.packageName to component.className
    }

    override fun readAction(intent: Intent): String? = intent.action

    override fun readFlags(intent: Intent): Int = intent.flags
}

/**
 * Safely rewrites guest Activity / Service [Intent]s and ContentProvider authorities to and from
 * the 16 pre-declared stub components (`StubActivity$PN`, `StubService$PN`, `StubContentProvider$PN`).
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
    ): AppResult<Intent> = rewriteComponentIntent(
        targetIntent = targetIntent,
        slotIndex = slotIndex,
        componentType = StubComponentType.ACTIVITY,
        targetPackageName = targetPackageName,
        targetClassName = targetClassName,
        userId = userId,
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
    ): AppResult<Intent> {
        val componentPair = carrier.readTargetComponent(targetIntent)
        val resolvedPkg = targetPackageName ?: componentPair?.first.orEmpty()
        val resolvedClass = targetClassName ?: componentPair?.second.orEmpty()
        val validationError = validateRewriteInputs(slotIndex, resolvedPkg, resolvedClass, userId)
        if (validationError != null) return AppResult.Failure(validationError)

        val stubClass = when (componentType) {
            StubComponentType.ACTIVITY -> StubComponentNames.stubActivityClassName(slotIndex)
            StubComponentType.SERVICE -> StubComponentNames.stubServiceClassName(slotIndex)
            StubComponentType.PROVIDER -> StubComponentNames.stubProviderClassName(slotIndex)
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
            flags = carrier.readFlags(targetIntent),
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
        const val EXTRA_TARGET_INTENT = "com.modlab.sandbox.extra.TARGET_INTENT"
        const val EXTRA_SLOT_INDEX = "com.modlab.sandbox.extra.SLOT_INDEX"
        const val EXTRA_COMPONENT_TYPE = "com.modlab.sandbox.extra.COMPONENT_TYPE"
        const val EXTRA_HOST_PACKAGE = "com.modlab.sandbox.extra.HOST_PACKAGE"
        const val EXTRA_STUB_CLASS = "com.modlab.sandbox.extra.STUB_CLASS"
        const val EXTRA_TARGET_PACKAGE = "com.modlab.sandbox.extra.TARGET_PACKAGE"
        const val EXTRA_TARGET_CLASS = "com.modlab.sandbox.extra.TARGET_CLASS"
        const val EXTRA_USER_ID = "com.modlab.sandbox.extra.USER_ID"

        const val CODE_REWRITE_FAILED = "ENG_BINDER_STUB_REWRITE"
        const val CODE_UNWRAP_FAILED = "ENG_BINDER_STUB_UNWRAP"
        const val CODE_INVALID_AUTHORITY = "ENG_BINDER_STUB_AUTH"
        const val CODE_MISSING_TARGET_COMPONENT = "ENG_BINDER_STUB_TARGET"
    }
}
