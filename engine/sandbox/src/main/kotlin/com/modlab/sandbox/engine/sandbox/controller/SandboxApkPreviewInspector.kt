package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.SandboxApkPreview
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.stealth.signature.OriginalSignatureExtractor
import java.io.File
import java.util.zip.ZipFile

/**
 * Coordinates non-destructive APK inspection and data-preserving atomic install/upgrade commits
 * for [ModLabSandboxAppController].
 */
internal class SandboxApkPreviewInspector(
    private val packageInstaller: SandboxPackageInstaller,
    private val packageStore: VirtualPackageStore,
    private val persistence: SandboxPersistenceAdapter,
    private val coreCoordinator: SandboxCoreCoordinator? = null,
    private val iconHydrator: VirtualAppIconHydrator? = null,
    private val snapshotStore: SandboxLaunchSnapshotStore? = null,
    private val signatureExtractor: (File, String, Long) -> PackageSignatureSnapshot? = ::defaultExtractSignature,
) {
    suspend fun installOrUpdate(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String> = emptyList(),
    ): AppResult<VirtualApp> {
        val preParsed = packageInstaller.inspectArchive(apkPath, userId, explicitSplitPaths)
        val existingApp = (preParsed as? AppResult.Success)?.data?.let { parsed ->
            // Stop running guest process BEFORE replacing mmap'd APK/.so files to avoid SIGBUS.
            coreCoordinator?.stopPackage(parsed.packageName, userId)
            lookupExistingApp(parsed.packageName, userId)
        }
        return when (val stageResult = packageInstaller.stageAndInstall(apkPath, userId, explicitSplitPaths)) {
            is AppResult.Failure -> stageResult
            is AppResult.Success -> persistInstalledRecord(stageResult.data, userId, existingApp)
        }
    }

    private suspend fun persistInstalledRecord(
        record: VirtualPackageRecord,
        userId: Int,
        existingApp: VirtualApp?,
    ): AppResult<VirtualApp> {
        val isUpgrade = existingApp != null
        val storeResult = packageStore.put(record)
        if (storeResult is AppResult.Failure) {
            if (!isUpgrade) packageInstaller.cleanupPackageFiles(record.packageName, userId)
            return storeResult
        }
        val isRunning = coreCoordinator?.isPackageRunning(record.packageName, userId) ?: false
        val virtualApp = record.toVirtualApp(isRunning = isRunning).copy(displayAlias = existingApp?.displayAlias)
        return when (val persistResult = persistence.upsertApp(virtualApp)) {
            is AppResult.Failure -> {
                if (!isUpgrade) {
                    packageStore.remove(record.packageName, userId)
                    packageInstaller.cleanupPackageFiles(record.packageName, userId)
                }
                persistResult
            }

            is AppResult.Success -> {
                snapshotStore?.clearByPackage(record.packageName, userId)
                virtualApp.iconPath?.let { SandboxIconMemoryCache.shared.evictPath(it) }
                iconHydrator?.resetAttempt(record.packageName, userId)
                AppResult.Success(virtualApp)
            }
        }
    }
    suspend fun inspect(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String> = emptyList(),
    ): AppResult<SandboxApkPreview> {
        val parsedResult = packageInstaller.inspectArchive(apkPath, userId, explicitSplitPaths)
        if (parsedResult is AppResult.Failure) return parsedResult
        val parsed = (parsedResult as AppResult.Success).data
        val existingApp = lookupExistingApp(parsed.packageName, userId)
        val existingBaseApk = File(packageInstaller.pathLayout.baseApkPath(userId, parsed.packageName))
        val isUpdate = existingApp != null || existingBaseApk.isFile
        val existingVersionCode = existingApp?.versionCode
            ?: packageStore.get(parsed.packageName, userId)?.versionCode
        val existingVersionName = existingApp?.versionName
            ?: packageStore.get(parsed.packageName, userId)?.versionName
        val signatureStatus = if (isUpdate) {
            compareSignatures(
                existingApk = existingBaseApk,
                incomingApk = File(apkPath),
                packageName = parsed.packageName,
                existingVersionCode = existingVersionCode ?: 0L,
                incomingVersionCode = parsed.versionCode,
            )
        } else {
            ApkSignatureStatus.NOT_APPLICABLE
        }
        val previewIconPath = packageInstaller.extractPreviewIcon(apkPath, parsed.packageName)
        return AppResult.Success(
            SandboxApkPreview(
                packageName = parsed.packageName,
                label = parsed.label,
                versionName = parsed.versionName,
                versionCode = parsed.versionCode,
                userId = userId,
                sourceApkPath = apkPath,
                splitApkPaths = parsed.splitApkPaths,
                isUpdate = isUpdate,
                installedVersionName = existingVersionName,
                installedVersionCode = existingVersionCode,
                installedDisplayAlias = existingApp?.displayAlias,
                installedIconPath = existingApp?.iconPath,
                previewIconPath = previewIconPath,
                isDowngrade = existingVersionCode != null && parsed.versionCode < existingVersionCode,
                signatureStatus = signatureStatus,
                isXposedModule = hasXposedArchiveMarker(File(apkPath)),
            ),
        )
    }

    private suspend fun lookupExistingApp(packageName: String, userId: Int): VirtualApp? =
        (persistence.getApp(packageName, userId) as? AppResult.Success)?.data

    private fun compareSignatures(
        existingApk: File,
        incomingApk: File,
        packageName: String,
        existingVersionCode: Long,
        incomingVersionCode: Long,
    ): ApkSignatureStatus {
        if (!existingApk.isFile || !incomingApk.isFile) {
            return ApkSignatureStatus.UNKNOWN
        }
        val existingSig = signatureExtractor(existingApk, packageName, existingVersionCode)
        val incomingSig = signatureExtractor(incomingApk, packageName, incomingVersionCode)
        val existingCerts = existingSig?.allCertificates()?.toSet().orEmpty()
        val incomingCerts = incomingSig?.allCertificates()?.toSet().orEmpty()
        return when {
            existingCerts.isEmpty() || incomingCerts.isEmpty() -> ApkSignatureStatus.UNKNOWN
            existingCerts.any { it in incomingCerts } -> ApkSignatureStatus.MATCHED
            else -> ApkSignatureStatus.MISMATCHED
        }
    }

    private fun PackageSignatureSnapshot.allCertificates(): List<String> =
        (signerCertsBase64 + pastSignerCertsBase64).filter { it.isNotBlank() }

    companion object {
        private const val ENTRY_LIBXPOSED_PROP = "META-INF/xposed/module.prop"
        private const val ENTRY_LEGACY_XPOSED_INIT = "assets/xposed_init"

        internal fun hasXposedArchiveMarker(apkFile: File): Boolean = runCatching {
            if (!apkFile.isFile || !apkFile.canRead()) return false
            ZipFile(apkFile).use { zip ->
                if (zip.getEntry(ENTRY_LIBXPOSED_PROP) != null) return true
                val legacyEntry = zip.getEntry(ENTRY_LEGACY_XPOSED_INIT) ?: return false
                zip.getInputStream(legacyEntry).bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.any { raw ->
                        val trimmed = raw.trim()
                        trimmed.isNotEmpty() && !trimmed.startsWith('#')
                    }
                }
            }
        }.getOrDefault(false)

        private fun defaultExtractSignature(
            apkFile: File,
            packageName: String,
            versionCode: Long,
        ): PackageSignatureSnapshot? =
            (OriginalSignatureExtractor.extractFromApkJar(apkFile, packageName, versionCode) as? AppResult.Success)
                ?.data
    }
}
