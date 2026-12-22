package com.modlab.sandbox.core.model

/**
 * Configuration policy governing anti-detection / stealth mitigations
 * inside guest sandbox processes.
 *
 * The global [enabled] master switch defaults to `true` alongside the four stable
 * mitigations (`hideProcMapsAndMountInfo`, `spoofOriginalSignature`,
 * `hideHostAndXposedPackages`, `spoofProcessAndCodePath`) and [lazyLoadXposedRuntime],
 * while high-overhead/experimental [interceptRawSyscall] defaults to `false`.
 * Use [StealthPolicy.DISABLED] for sandbox-hosted Xposed module manager processes.
 */
data class StealthPolicy(
    val enabled: Boolean = true,
    val hideProcMapsAndMountInfo: Boolean = true,
    val spoofOriginalSignature: Boolean = true,
    val hideHostAndXposedPackages: Boolean = true,
    val spoofProcessAndCodePath: Boolean = true,
    val lazyLoadXposedRuntime: Boolean = true,
    val interceptRawSyscall: Boolean = false,
    val spoofedInstallerPackage: String = DEFAULT_INSTALLER_PACKAGE,
) {
    val isProcHidingActive: Boolean
        get() = enabled && hideProcMapsAndMountInfo

    val isSignatureSpoofingActive: Boolean
        get() = enabled && spoofOriginalSignature

    val isPackageHidingActive: Boolean
        get() = enabled && hideHostAndXposedPackages

    val isCodePathSpoofingActive: Boolean
        get() = enabled && spoofProcessAndCodePath

    val isLazyXposedActive: Boolean
        get() = lazyLoadXposedRuntime

    val isRawSyscallInterceptionActive: Boolean
        get() = enabled && interceptRawSyscall

    companion object {
        const val DEFAULT_INSTALLER_PACKAGE = "com.android.vending"

        val DISABLED = StealthPolicy(
            enabled = false,
            hideProcMapsAndMountInfo = false,
            spoofOriginalSignature = false,
            hideHostAndXposedPackages = false,
            spoofProcessAndCodePath = false,
            lazyLoadXposedRuntime = true,
            interceptRawSyscall = false,
        )
    }
}

enum class AppStealthMode {
    FOLLOW_GLOBAL,
    CUSTOM,
}

/**
 * Per-app stealth policy override keyed by `(packageName, userId)`.
 *
 * When [mode] is [AppStealthMode.FOLLOW_GLOBAL], launch bundles inherit the global
 * [StealthPolicy]; when [AppStealthMode.CUSTOM], [policy] overrides the global settings.
 */
data class AppStealthPolicyOverride(
    val packageName: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val mode: AppStealthMode = AppStealthMode.FOLLOW_GLOBAL,
    val policy: StealthPolicy = StealthPolicy(),
    val updatedAtMs: Long = 0L,
) {
    fun resolveEffectivePolicy(globalPolicy: StealthPolicy): StealthPolicy = when (mode) {
        AppStealthMode.FOLLOW_GLOBAL -> globalPolicy
        AppStealthMode.CUSTOM -> policy
    }
}

/**
 * Pure JVM snapshot of an APK's original signing certificate chain, used by
 * stealth signature-spoofing hooks without depending on Android SDK types.
 */
data class PackageSignatureSnapshot(
    val packageName: String,
    val versionCode: Long,
    val signerCertsBase64: List<String> = emptyList(),
    val pastSignerCertsBase64: List<String> = emptyList(),
    val hasMultipleSigners: Boolean = false,
)
