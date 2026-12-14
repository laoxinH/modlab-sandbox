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

data class VirtualMetaEntry(val key: String, val type: String, val value: String) {
    companion object {
        const val TYPE_STRING = "STRING"
        const val TYPE_INT = "INT"
        const val TYPE_BOOLEAN = "BOOLEAN"
        const val TYPE_FLOAT = "FLOAT"
        const val TYPE_LONG = "LONG"
    }
}

data class VirtualComponentRecord(
    val packageName: String,
    val className: String,
    val kind: VirtualComponentKind,
    val processName: String = packageName,
    val exported: Boolean = false,
    val permission: String? = null,
    val authorities: List<String> = emptyList(),
    val intentFilters: List<VirtualIntentFilter> = emptyList(),
    val theme: Int = 0,
    val flags: Int = 0,
    val launchMode: Int = 0,
    val configChanges: Int = 0,
    val softInputMode: Int = 0,
    val screenOrientation: Int = SCREEN_ORIENTATION_UNSPECIFIED,
    val taskAffinity: String? = null,
    val icon: Int = 0,
    val labelRes: Int = 0,
    val grantUriPermissions: Boolean = false,
    val initOrder: Int = 0,
    val multiprocess: Boolean = false,
    val isTranslucent: Boolean = false,
    val enabled: Boolean = true,
    val metaData: List<VirtualMetaEntry> = emptyList(),
) {
    companion object {
        const val SCREEN_ORIENTATION_UNSPECIFIED = -1
    }
}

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
    val minSdkVersion: Int = DEFAULT_MIN_SDK,
    val theme: Int = 0,
    val flags: Int = 0,
    val icon: Int = 0,
    val labelRes: Int = 0,
    val metaData: List<VirtualMetaEntry> = emptyList(),
    val requestedPermissions: List<String> = emptyList(),
    val components: List<VirtualComponentRecord> = emptyList(),
    val iconPath: String? = null,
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
        iconPath = iconPath,
    )

    companion object {
        const val DEFAULT_TARGET_SDK = 35
        const val DEFAULT_MIN_SDK = 21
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
