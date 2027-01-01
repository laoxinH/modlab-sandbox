package com.modlab.sandbox.core.model

/**
 * Represents a guest application instance installed inside the ModLab virtual sandbox.
 *
 * [userId] = 0 represents the primary instance; [userId] > 0 represents an isolated multi-instance clone.
 */
data class VirtualApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val userId: Int = DEFAULT_USER_ID,
    val isRunning: Boolean = false,
    val displayAlias: String? = null,
    val iconPath: String? = null,
) {
    val isClone: Boolean
        get() = userId > DEFAULT_USER_ID

    val displayTitle: String
        get() = displayAlias?.trim()?.takeIf { it.isNotEmpty() } ?: label

    val instanceKey: String
        get() = "$packageName:$userId"

    companion object {
        const val DEFAULT_USER_ID = 0
        const val MAX_CLONES_PER_PACKAGE = 16
    }
}

/**
 * Host shared public storage directories that can be exempted from sandbox external storage redirection.
 *
 * Private app data directories (`/data/data/<pkg>`, `/sdcard/Android/data/<pkg>`) are NEVER exempted.
 */
enum class SharedPublicDirectory(val relativePath: String, val displayName: String) {
    DOWNLOAD(relativePath = "Download", displayName = "下载 (Download)"),
    DCIM(relativePath = "DCIM", displayName = "相册 (DCIM)"),
    PICTURES(relativePath = "Pictures", displayName = "图片 (Pictures)"),
    DOCUMENTS(relativePath = "Documents", displayName = "文档 (Documents)"),
    ;

    fun toExemptPrefixes(userId: Int = VirtualApp.DEFAULT_USER_ID): Set<String> = buildSet {
        add("/sdcard/$relativePath")
        add("/storage/emulated/0/$relativePath")
        add("/storage/self/primary/$relativePath")
        if (userId > VirtualApp.DEFAULT_USER_ID) {
            add("/storage/emulated/$userId/$relativePath")
        }
    }

    companion object {
        fun fromStoredName(raw: String): SharedPublicDirectory? = entries.firstOrNull { it.name == raw }

        fun Collection<SharedPublicDirectory>.toAllExemptPrefixes(
            userId: Int = VirtualApp.DEFAULT_USER_ID,
        ): Set<String> = flatMapTo(linkedSetOf()) { it.toExemptPrefixes(userId) }
    }
}

/**
 * Summary returned after exporting a sandboxed app instance's isolated data to a ZIP archive.
 */
data class SandboxBackupSummary(
    val packageName: String,
    val userId: Int,
    val fileCount: Int,
    val totalBytes: Long,
    val exportedAtMs: Long,
)

/**
 * Summary returned after restoring a sandboxed app instance's isolated data from a ZIP archive.
 */
data class SandboxRestoreSummary(
    val packageName: String,
    val sourceUserId: Int,
    val targetUserId: Int,
    val restoredFileCount: Int,
    val restoredBytes: Long,
)

/**
 * Storage breakdown for a sandboxed guest application instance.
 *
 * [dataBytes] covers isolated private data (`data/` excluding `cache`/`code_cache` plus `data_de/`)
 * and isolated external non-cache files (`external/Android/data/<pkg>` excluding `cache/`).
 * [cacheBytes] covers internal `cache/`, `code_cache/`, sandbox `cache/<pkg>`, and external `cache/`.
 * [externalBytes] reports the subset stored under isolated external storage (`external/Android/data/<pkg>`).
 */
data class SandboxAppStorageStats(
    val packageName: String,
    val userId: Int,
    val dataBytes: Long,
    val cacheBytes: Long,
    val externalBytes: Long = 0L,
) {
    val totalBytes: Long
        get() = dataBytes + cacheBytes
}

enum class ModuleSource {
    HOST_INSTALLED,
    LOCAL_IMPORTED,
}

/**
 * Controls how an Xposed module's manager UI & ContentProvider/Broadcast IPC are hosted.
 *
 * - [HOST_DIRECT]: Default for host-installed modules. Zero sandbox clone; guest IPC passes
 *   through directly to the host-installed module process.
 * - [SANDBOX_SAME_UID]: Opt-in compatibility mode (and auto-selected for standalone local modules
 *   declaring UI/providers when absent on host). Runs the module inside ModLab's same-UID sandbox
 *   so same-UID provider/broadcast checks succeed without affecting target guest stealth policies.
 */
enum class ModuleHostingMode {
    HOST_DIRECT,
    SANDBOX_SAME_UID,
}

data class XposedModule(
    val packageName: String,
    val name: String,
    val versionName: String,
    val apiVersion: Int,
    val source: ModuleSource,
    val apkPath: String,
    val isEnabled: Boolean = false,
    val defaultScopes: List<String> = emptyList(),
    val staticScope: Boolean = false,
    val settingsActivityClassName: String? = null,
    val hasXposedServiceProvider: Boolean = false,
    val hostingMode: ModuleHostingMode = ModuleHostingMode.HOST_DIRECT,
    val advertiseSystemCapCompat: Boolean = false,
    val hasCustomContentProvider: Boolean = false,
) {
    val isSandboxSameUidHosted: Boolean
        get() = hostingMode == ModuleHostingMode.SANDBOX_SAME_UID

    val isLegacyApi: Boolean
        get() = apiVersion in LEGACY_MIN_API_VERSION..LEGACY_MAX_API_VERSION

    val needsManagerOrProviderHosting: Boolean
        get() = !settingsActivityClassName.isNullOrBlank() || hasXposedServiceProvider || hasCustomContentProvider

    companion object {
        const val LEGACY_MIN_API_VERSION = 82
        const val LEGACY_MAX_API_VERSION = 93
    }
}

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
    val sandboxVersionCode: Long? = null,
) {
    val hasSplitApks: Boolean
        get() = splitApkPaths.isNotEmpty()

    /** True when the host package has a newer versionCode than the copy installed in the sandbox. */
    val hasUpdate: Boolean
        get() = isAlreadyInSandbox && sandboxVersionCode != null && versionCode > sandboxVersionCode
}
