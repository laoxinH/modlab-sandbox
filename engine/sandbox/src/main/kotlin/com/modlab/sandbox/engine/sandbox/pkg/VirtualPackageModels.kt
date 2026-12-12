package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.model.VirtualApp

enum class VirtualComponentKind {
    ACTIVITY,
    SERVICE,
    RECEIVER,
    PROVIDER,
}

data class VirtualIntentFilter(
    val actions: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
    val schemes: Set<String> = emptySet(),
    val mimeTypes: Set<String> = emptySet(),
    val authorities: Set<String> = emptySet(),
)

data class VirtualComponentRecord(
    val packageName: String,
    val className: String,
    val kind: VirtualComponentKind,
    val processName: String = packageName,
    val exported: Boolean = false,
    val permission: String? = null,
    val authorities: List<String> = emptyList(),
    val intentFilters: List<VirtualIntentFilter> = emptyList(),
)

data class VirtualPackageRecord(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val baseApkPath: String,
    val splitApkPaths: List<String> = emptyList(),
    val nativeLibDir: String,
    val applicationClassName: String? = null,
    val appComponentFactory: String? = null,
    val targetSdkVersion: Int = DEFAULT_TARGET_SDK,
    val components: List<VirtualComponentRecord> = emptyList(),
) {
    fun allApkPaths(): List<String> = buildList {
        add(baseApkPath)
        addAll(splitApkPaths)
    }

    fun toVirtualApp(isRunning: Boolean = false): VirtualApp = VirtualApp(
        packageName = packageName,
        label = label,
        versionName = versionName,
        versionCode = versionCode,
        userId = userId,
        isRunning = isRunning,
    )

    companion object {
        const val DEFAULT_TARGET_SDK = 35
    }
}

data class VirtualIntentQuery(
    val action: String? = null,
    val categories: Set<String> = emptySet(),
    val packageName: String? = null,
    val className: String? = null,
    val scheme: String? = null,
    val mimeType: String? = null,
    val authority: String? = null,
)
