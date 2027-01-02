package com.modlab.sandbox.core.model

/**
 * Certificate comparison status between an incoming APK archive and an already-installed
 * sandbox instance of the same `(packageName, userId)`.
 */
enum class ApkSignatureStatus {
    MATCHED,
    MISMATCHED,
    NOT_APPLICABLE,
    UNKNOWN,
}

/**
 * Pure-JVM preview metadata produced before installing or updating an APK inside the sandbox.
 */
data class SandboxApkPreview(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val sourceApkPath: String,
    val splitApkPaths: List<String> = emptyList(),
    val isUpdate: Boolean = false,
    val installedVersionName: String? = null,
    val installedVersionCode: Long? = null,
    val installedDisplayAlias: String? = null,
    val installedIconPath: String? = null,
    val previewIconPath: String? = null,
    val isDowngrade: Boolean = false,
    val signatureStatus: ApkSignatureStatus = ApkSignatureStatus.NOT_APPLICABLE,
    val isXposedModule: Boolean = false,
) {
    val displayTitle: String
        get() = installedDisplayAlias?.trim()?.takeIf { it.isNotEmpty() } ?: label

    val isClone: Boolean
        get() = userId > VirtualApp.DEFAULT_USER_ID

    val effectiveIconPath: String?
        get() = previewIconPath?.takeIf { it.isNotBlank() } ?: installedIconPath?.takeIf { it.isNotBlank() }
}
