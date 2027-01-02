package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.bootstrap.XposedServiceHandshakeInjector
import com.modlab.sandbox.engine.sandbox.diagnostics.XposedLogRingBuffer
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.xposed.AndroidHostPackageProvider
import com.modlab.sandbox.engine.xposed.DualSourceModuleLoader
import java.io.File

internal data class ParsedLocalModuleCandidate(val module: XposedModule, val versionCode: Long?)

/**
 * Read-only helper that inspects local Xposed module APKs for metadata, Manifest hosting traits,
 * and archive `versionCode` without modifying Room schemas.
 */
internal class LocalModuleApkInspector(
    private val moduleLoader: DualSourceModuleLoader,
    private val apkPackageParser: ApkPackageParser,
    private val logger: ModLabLogger,
    private val xposedLogRingBuffer: XposedLogRingBuffer,
) {
    fun inspectCandidate(apkPath: String): AppResult<ParsedLocalModuleCandidate> {
        val sourceFile = File(apkPath)
        val parsedRecord = (apkPackageParser.parseArchive(apkPath) as? AppResult.Success)?.data
        val resolvedPkg = parsedRecord?.packageName ?: sourceFile.nameWithoutExtension
        val settingsActivity = parsedRecord?.let(::resolveLocalSettingsActivity)
        val hasServiceProvider = parsedRecord?.components?.let { components ->
            XposedServiceHandshakeInjector.hasXposedServiceProvider(components)
        } == true
        val hasCustomProvider = parsedRecord?.components?.any { comp ->
            comp.kind == VirtualComponentKind.PROVIDER &&
                comp.authorities.any { auth ->
                    AndroidHostPackageProvider.isCustomModuleProvider(comp.className, auth)
                }
        } == true

        return when (
            val inspected = moduleLoader.inspectLocalApk(
                apkFile = sourceFile,
                packageName = resolvedPkg,
                displayName = parsedRecord?.label,
                versionName = parsedRecord?.versionName,
                settingsActivityClassName = settingsActivity,
                hasXposedServiceProvider = hasServiceProvider,
                hasCustomContentProvider = hasCustomProvider,
            )
        ) {
            is AppResult.Failure -> {
                recordLocalImportFailureDiagnostic(resolvedPkg, apkPath, inspected.error.code, inspected.error.message)
                inspected
            }

            is AppResult.Success -> AppResult.Success(
                ParsedLocalModuleCandidate(
                    module = inspected.data.module,
                    versionCode = parsedRecord?.versionCode,
                ),
            )
        }
    }

    fun readArchiveVersionCode(apkPath: String): Long? {
        val file = File(apkPath)
        if (!file.isFile || !file.canRead()) return null
        return (apkPackageParser.parseArchive(apkPath) as? AppResult.Success)?.data?.versionCode
    }

    private fun recordLocalImportFailureDiagnostic(
        modulePackage: String,
        apkPath: String,
        errorCode: String,
        reason: String,
    ) {
        logger.w(
            TAG,
            "Rejected local Xposed module APK during inspection",
            mapOf("module" to modulePackage, "code" to errorCode, "apkPath" to apkPath, "reason" to reason),
        )
        xposedLogRingBuffer.appendBatch(
            listOf(
                XposedLogEntry(
                    id = 0L,
                    timestampMs = System.currentTimeMillis(),
                    level = XposedLogLevel.WARN,
                    modulePackage = modulePackage,
                    targetPackage = "",
                    userId = VirtualApp.DEFAULT_USER_ID,
                    slotIndex = -1,
                    tag = TAG,
                    message = "[$errorCode] $reason",
                ),
            ),
        )
    }

    companion object {
        private const val TAG = "XposedModuleController"
        private const val ACTION_MAIN = "android.intent.action.MAIN"

        internal fun resolveLocalSettingsActivity(record: VirtualPackageRecord): String? {
            val activities = record.components.filter { it.kind == VirtualComponentKind.ACTIVITY }
            for (category in AndroidHostPackageProvider.SETTINGS_CATEGORIES_PRIORITY) {
                val matching = activities.filter { comp ->
                    comp.intentFilters.any { filter ->
                        ACTION_MAIN in filter.actions && category in filter.categories
                    }
                }
                val match = matching.firstOrNull { it.enabled } ?: matching.firstOrNull()
                if (match != null) return match.className
            }
            return null
        }
    }
}
