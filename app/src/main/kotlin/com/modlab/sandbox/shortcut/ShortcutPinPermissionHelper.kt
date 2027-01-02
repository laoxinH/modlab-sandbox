package com.modlab.sandbox.shortcut

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings

enum class ShortcutPinPermissionStatus {
    ALLOWED,
    DENIED,
    UNKNOWN,
}

/**
 * Safely probes OEM-specific home-screen shortcut permissions (e.g. MIUI/HyperOS AppOps op `10017`)
 * and builds fallback permission-settings intents without impacting stock AOSP / Pixel behavior.
 */
object ShortcutPinPermissionHelper {
    const val OP_INSTALL_SHORTCUT_MIUI = 10017
    private const val ACTION_MIUI_APP_PERM_EDITOR = "miui.intent.action.APP_PERM_EDITOR"
    private const val PACKAGE_MIUI_SECURITY_CENTER = "com.miui.securitycenter"
    private const val EXTRA_MIUI_PACKAGE_NAME = "extra_pkgname"
    private const val MODE_ALLOWED = 0
    private const val MODE_IGNORED = 1
    private const val MODE_ERRORED = 2

    fun mapAppOpMode(mode: Int?): ShortcutPinPermissionStatus = when (mode) {
        MODE_ALLOWED -> ShortcutPinPermissionStatus.ALLOWED
        MODE_IGNORED, MODE_ERRORED -> ShortcutPinPermissionStatus.DENIED
        else -> ShortcutPinPermissionStatus.UNKNOWN
    }

    fun checkPermissionStatus(context: Context): ShortcutPinPermissionStatus {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return ShortcutPinPermissionStatus.UNKNOWN
        val mode = runCatching {
            val method = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
            )
            method.invoke(appOps, OP_INSTALL_SHORTCUT_MIUI, Process.myUid(), context.packageName) as? Int
        }.getOrNull()
        return mapAppOpMode(mode)
    }

    fun buildPermissionSettingsIntents(packageName: String, isActivityContext: Boolean): List<Intent> {
        val candidates = listOf(
            Intent(ACTION_MIUI_APP_PERM_EDITOR)
                .setPackage(PACKAGE_MIUI_SECURITY_CENTER)
                .putExtra(EXTRA_MIUI_PACKAGE_NAME, packageName),
            Intent(ACTION_MIUI_APP_PERM_EDITOR)
                .putExtra(EXTRA_MIUI_PACKAGE_NAME, packageName),
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ),
        )
        if (isActivityContext) return candidates
        return candidates.onEach { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }

    fun openShortcutPermissionSettings(context: Context): Boolean {
        val packageManager = context.packageManager
        val intents = buildPermissionSettingsIntents(
            packageName = context.packageName,
            isActivityContext = context is Activity,
        )
        for (intent in intents) {
            val canResolve = runCatching { intent.resolveActivity(packageManager) != null }.getOrDefault(false)
            if (!canResolve) continue
            val started = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (started) return true
        }
        return false
    }
}
