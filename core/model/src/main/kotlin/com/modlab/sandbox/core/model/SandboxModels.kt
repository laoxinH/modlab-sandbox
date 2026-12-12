package com.modlab.sandbox.core.model

/**
 * Represents a guest application installed inside the ModLab virtual sandbox.
 *
 * [userId] defaults to 0 for Phase 1 single-user mode and is reserved for Phase 2 multi-user support.
 */
data class VirtualApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val userId: Int = DEFAULT_USER_ID,
    val isRunning: Boolean = false,
) {
    companion object {
        const val DEFAULT_USER_ID = 0
    }
}

enum class ModuleSource {
    HOST_INSTALLED,
    LOCAL_IMPORTED,
}

data class XposedModule(
    val packageName: String,
    val name: String,
    val versionName: String,
    val apiVersion: Int,
    val source: ModuleSource,
    val apkPath: String,
    val isEnabled: Boolean = false,
)

data class ModuleScope(
    val modulePackageName: String,
    val targetPackageName: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
)

/**
 * Pure JVM domain representation of an application installed on the host device
 * that can be cloned into the ModLab virtual sandbox (including Play Store Split APKs).
 */
data class HostInstalledApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val sourceApkPath: String,
    val splitApkPaths: List<String> = emptyList(),
    val isSystemApp: Boolean = false,
    val isAlreadyInSandbox: Boolean = false,
) {
    val hasSplitApks: Boolean
        get() = splitApkPaths.isNotEmpty()
}
