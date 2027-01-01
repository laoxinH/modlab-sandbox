package com.modlab.sandbox

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.engine.api.XposedModuleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.zip.ZipFile

/**
 * Pure decision helper determining whether a host package broadcast should trigger a lightweight
 * Xposed module sync, avoiding expensive full-device scans when ordinary apps are installed.
 */
internal object HostModulePackageChangePolicy {
    suspend fun shouldTriggerSync(
        action: String?,
        packageName: String?,
        hostPackageName: String,
        isReplacing: Boolean,
        isKnownModule: suspend (String) -> Boolean,
        hasXposedModuleProp: (String) -> Boolean,
    ): Boolean {
        if (packageName.isNullOrBlank() || packageName == hostPackageName) return false
        return when (action) {
            Intent.ACTION_PACKAGE_REMOVED -> !isReplacing && isKnownModule(packageName)

            Intent.ACTION_PACKAGE_ADDED,
            Intent.ACTION_PACKAGE_REPLACED,
            -> isKnownModule(packageName) || hasXposedModuleProp(packageName)

            else -> false
        }
    }
}

/**
 * Dynamically registered receiver in [ModLabApplication] that keeps host-installed Xposed module
 * metadata and `apkPath` synchronized when modules are installed, upgraded, or removed.
 */
class HostModulePackageChangeReceiver(
    private val moduleControllerProvider: () -> XposedModuleController,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pkgName = intent.data?.schemeSpecificPart ?: return
        val isReplacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        val pendingResult = goAsync()
        scope.launch {
            try {
                val controller = moduleControllerProvider()
                val shouldSync = HostModulePackageChangePolicy.shouldTriggerSync(
                    action = action,
                    packageName = pkgName,
                    hostPackageName = context.packageName,
                    isReplacing = isReplacing,
                    isKnownModule = { pkg ->
                        runCatching {
                            controller.observeModules().first().any { it.packageName == pkg }
                        }.getOrDefault(false)
                    },
                    hasXposedModuleProp = { pkg -> hasXposedMetadataEntry(context, pkg) },
                )
                if (shouldSync) {
                    logger.i(
                        TAG,
                        "Host module package changed; triggering lightweight sync",
                        mapOf("action" to action, "packageName" to pkgName),
                    )
                    controller.refreshHostModules()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "HostModulePkgReceiver"
        private const val UTF8_BOM = "\uFEFF"
        private const val ENTRY_MODULE_PROP = "META-INF/xposed/module.prop"
        private const val ENTRY_LEGACY_XPOSED_INIT = "assets/xposed_init"

        fun createIntentFilter(): IntentFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }

        internal fun hasXposedMetadataEntry(context: Context, packageName: String): Boolean = runCatching {
            val appInfo = context.packageManager.getApplicationInfo(
                packageName,
                PackageManager.ApplicationInfoFlags.of(0L),
            )
            val sourceApk = File(appInfo.sourceDir ?: return false)
            hasXposedMetadataInApk(sourceApk)
        }.getOrDefault(false)

        internal fun hasXposedMetadataInApk(sourceApk: File): Boolean = runCatching {
            if (!sourceApk.isFile || !sourceApk.canRead()) return false
            ZipFile(sourceApk).use { zip ->
                if (zip.getEntry(ENTRY_MODULE_PROP) != null) return true
                val legacyEntry = zip.getEntry(ENTRY_LEGACY_XPOSED_INIT) ?: return false
                zip.getInputStream(legacyEntry).bufferedReader(Charsets.UTF_8).use { reader ->
                    reader.lineSequence().any { line ->
                        line.removePrefix(UTF8_BOM).substringBefore('#').trim().isNotEmpty()
                    }
                }
            }
        }.getOrDefault(false)
    }
}
