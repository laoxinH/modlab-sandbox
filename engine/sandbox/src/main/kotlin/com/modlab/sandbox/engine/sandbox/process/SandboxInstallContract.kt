package com.modlab.sandbox.engine.sandbox.process

import android.content.ComponentName
import android.content.Intent
import android.content.IntentSender
import com.modlab.sandbox.core.model.VirtualApp

/**
 * Shared intent contract between guest-side install interceptors (`engine:sandbox`) and
 * the host-side M3 Expressive installer Activity (`app`: `SandboxPackageInstallActivity`).
 */
object SandboxInstallContract {
    const val INSTALLER_ACTIVITY_CLASS = "com.modlab.sandbox.installer.SandboxPackageInstallActivity"
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    const val EXTRA_APK_PATH = "com.modlab.sandbox.extra.INSTALL_APK_PATH"
    const val EXTRA_SPLIT_APK_PATHS = "com.modlab.sandbox.extra.INSTALL_SPLIT_APK_PATHS"
    const val EXTRA_USER_ID = "com.modlab.sandbox.extra.INSTALL_USER_ID"
    const val EXTRA_CALLING_PACKAGE = "com.modlab.sandbox.extra.INSTALL_CALLING_PACKAGE"
    const val EXTRA_CLEANUP_PATH = "com.modlab.sandbox.extra.INSTALL_CLEANUP_PATH"
    const val EXTRA_STATUS_RECEIVER = "com.modlab.sandbox.extra.INSTALL_STATUS_RECEIVER"

    fun createInstallerActivityIntent(
        hostPackageName: String,
        apkPath: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        callingPackageName: String,
        splitApkPaths: List<String> = emptyList(),
        cleanupPath: String? = null,
        statusReceiver: IntentSender? = null,
    ): Intent = Intent().apply {
        component = ComponentName(hostPackageName, INSTALLER_ACTIVITY_CLASS)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra(EXTRA_APK_PATH, apkPath)
        putExtra(EXTRA_USER_ID, userId)
        putExtra(EXTRA_CALLING_PACKAGE, callingPackageName)
        if (splitApkPaths.isNotEmpty()) {
            putStringArrayListExtra(EXTRA_SPLIT_APK_PATHS, ArrayList(splitApkPaths))
        }
        if (!cleanupPath.isNullOrBlank()) {
            putExtra(EXTRA_CLEANUP_PATH, cleanupPath)
        }
        if (statusReceiver != null) {
            putExtra(EXTRA_STATUS_RECEIVER, statusReceiver)
        }
    }
}
