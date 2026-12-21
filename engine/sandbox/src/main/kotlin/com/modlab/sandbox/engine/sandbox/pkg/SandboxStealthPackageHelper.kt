package com.modlab.sandbox.engine.sandbox.pkg

import android.content.pm.ApplicationInfo
import android.content.pm.InstallSourceInfo
import android.content.pm.PackageInfo
import android.content.pm.SigningInfo
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.binder.proxies.ParceledListSliceFilter
import com.modlab.sandbox.engine.stealth.path.StealthVirtualCodePath
import com.modlab.sandbox.engine.stealth.pm.StealthPackageFilter
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import com.modlab.sandbox.engine.stealth.signature.SigningInfoBuilder
import java.io.File

/**
 * Host real-install coordinates for the active guest package, validated before guest IO hooks run.
 */
data class GuestRealInstallPaths(
    val sourceDir: String = "",
    val splitDirs: List<String> = emptyList(),
    val nativeLibDir: String = "",
    val nativeLibDirSafe: Boolean? = null,
    val fileExists: (String) -> Boolean = { path -> File(path).isFile },
    val dirHasNativeLibs: (String) -> Boolean = NativeLibExtractor::isSafeRealNativeLibDir,
)

/**
 * Encapsulates Phase 2B stealth behavior for [SandboxVirtualPackageDelegate]:
 * package visibility filtering, installer spoofing, `InstallSourceInfo` construction,
 * original signature verification / injection, and unified `/data/app` code-path mapping.
 */
internal class SandboxStealthPackageHelper(
    private val stealthPolicy: StealthPolicy = StealthPolicy(),
    private val packageSignature: PackageSignatureSnapshot? = null,
    hiddenPackageNames: Set<String> = emptySet(),
    private val activeLoadedModulePackages: Set<String> = emptySet(),
    private val hostPackageName: String = DEFAULT_HOST_PACKAGE,
    private val activeGuestPackageName: String? = null,
    private val realInstallPaths: GuestRealInstallPaths = GuestRealInstallPaths(),
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
    private val signingInfoBuilder: SigningInfoBuilder = SigningInfoBuilder(reflector),
    private val installSourceInfoFactory: ((String) -> Any?)? = null,
    private val callerStackProvider: () -> Array<StackTraceElement> = { Thread.currentThread().stackTrace },
) {
    private val packageFilter = StealthPackageFilter(
        policy = stealthPolicy,
        hostPackageName = hostPackageName,
        xposedModulePackages = hiddenPackageNames,
        guestPackageName = activeGuestPackageName,
    )

    fun isHiddenPackage(packageName: String): Boolean {
        val isAllowedInternalCaller =
            (packageName == hostPackageName && isCalledFromFrameworkProviderLoader()) ||
                (packageName in activeLoadedModulePackages && isCalledFromActiveModule(packageName))
        return packageFilter.shouldHidePackage(packageName) && !isAllowedInternalCaller
    }

    private fun isCalledFromFrameworkProviderLoader(): Boolean {
        val stack = runCatching { callerStackProvider() }.getOrNull() ?: return false
        return stack.any { frame ->
            frame.className == ACTIVITY_THREAD_CLASS &&
                (frame.methodName == METHOD_INSTALL_PROVIDER || frame.methodName == METHOD_INSTALL_CONTENT_PROVIDERS)
        }
    }

    private fun isCalledFromActiveModule(modulePackage: String): Boolean {
        val stack = runCatching { callerStackProvider() }.getOrNull() ?: return false
        val prefix = "$modulePackage."
        return stack.any { frame ->
            frame.className.startsWith(prefix) || frame.className == modulePackage
        }
    }

    fun resolveInstallerPackage(): String = packageFilter.resolveInstallerPackage(hostPackageName)

    fun resolveHasSigningCertificate(packageName: String, certificate: ByteArray, type: Int): Boolean? {
        val snapshot = packageSignature
        return if (stealthPolicy.isSignatureSpoofingActive && snapshot != null && snapshot.packageName == packageName) {
            PackageSignatureCache.verifyCertificate(snapshot, certificate, type)
        } else {
            null
        }
    }

    fun resolvePackagesForUid(
        uid: Int,
        hostUid: Int,
        virtualPackages: List<String>,
        activeCallerPackage: String? = null,
    ): Array<String>? {
        if (hostUid <= 0 || uid != hostUid) {
            return null
        }
        val normalizedCaller = activeCallerPackage?.trim()?.takeIf { it.isNotEmpty() }
        val candidates = buildList {
            normalizedCaller?.let(::add)
            activeGuestPackageName?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            addAll(virtualPackages)
        }.distinct()
        if (candidates.isEmpty()) return null
        val filtered = if (stealthPolicy.isPackageHidingActive) {
            candidates.filter { pkg -> pkg == normalizedCaller || !isHiddenPackage(pkg) }
        } else {
            candidates
        }
        return filtered.takeIf { it.isNotEmpty() }?.toTypedArray()
    }

    fun filterInstalledResult(result: Any?): Any? = if (stealthPolicy.isPackageHidingActive) {
        ParceledListSliceFilter.filterHidden(result, packageFilter::shouldHidePackage)
    } else {
        result
    }

    fun buildInstallSourceInfo(): Any? {
        val installer = resolveInstallerPackage()
        installSourceInfoFactory?.let { return it(installer) }
        return tryBuildFrameworkInstallSourceInfo(installer)
    }

    fun applyVirtualCodePaths(appInfo: ApplicationInfo, record: VirtualPackageRecord) {
        if (!stealthPolicy.isCodePathSpoofingActive && !stealthPolicy.isProcHidingActive) return
        val matchingReal = realInstallPaths.takeIf {
            activeGuestPackageName == null || record.packageName == activeGuestPackageName
        } ?: GuestRealInstallPaths()
        val visible = StealthVirtualCodePath.resolveVisiblePaths(
            packageName = record.packageName,
            userId = record.userId,
            fallbackSplitApkPaths = record.splitApkPaths,
            realInstallSourceDir = matchingReal.sourceDir,
            realInstallSplitDirs = matchingReal.splitDirs,
            realInstallNativeLibDir = matchingReal.nativeLibDir,
            realNativeLibDirSafe = matchingReal.nativeLibDirSafe,
            fileExists = matchingReal.fileExists,
            dirHasNativeLibs = matchingReal.dirHasNativeLibs,
        )
        appInfo.sourceDir = visible.baseApkPath
        appInfo.publicSourceDir = visible.baseApkPath
        if (visible.splitApkPaths.isNotEmpty()) {
            val splits = visible.splitApkPaths.toTypedArray()
            appInfo.splitSourceDirs = splits
            appInfo.splitPublicSourceDirs = splits
        }
        appInfo.nativeLibraryDir = visible.nativeLibDir
        val virtualDataDir = "/data/user/0/${record.packageName}"
        val virtualDeDataDir = "/data/user_de/0/${record.packageName}"
        appInfo.dataDir = virtualDataDir
        appInfo.deviceProtectedDataDir = virtualDeDataDir
        val credField = reflector.findField(ApplicationInfo::class.java, "credentialProtectedDataDir")
        if (credField is AppResult.Success) {
            reflector.setFieldValue(credField.data, appInfo, virtualDataDir)
        }
    }

    @Suppress("DEPRECATION")
    fun applySignatureSpoofing(
        packageInfo: PackageInfo,
        record: VirtualPackageRecord,
        includeSigningInfo: Boolean = false,
        lazySignatureResolver: ((VirtualPackageRecord) -> PackageSignatureSnapshot?)? = null,
    ) {
        val snapshot = when {
            packageSignature != null && packageSignature.packageName == record.packageName &&
                (stealthPolicy.isSignatureSpoofingActive || includeSigningInfo) -> packageSignature

            includeSigningInfo -> lazySignatureResolver?.invoke(record)

            else -> null
        } ?: return
        val signingInfo = (signingInfoBuilder.buildSigningInfo(snapshot) as? AppResult.Success)?.data
        if (signingInfo != null) {
            packageInfo.signingInfo = signingInfo
        }
        val signatures = (signingInfoBuilder.buildSignatures(snapshot) as? AppResult.Success)?.data
        if (signatures != null && signatures.isNotEmpty()) {
            packageInfo.signatures = signatures
        }
    }

    private fun tryBuildFrameworkInstallSourceInfo(installer: String): InstallSourceInfo? {
        val sixArg = tryConstructSixArgInstallSource(installer)
        if (sixArg != null) return sixArg
        return tryConstructFourArgInstallSource(installer)
    }

    private fun tryConstructSixArgInstallSource(installer: String): InstallSourceInfo? {
        val ctorResult = reflector.findConstructor(
            InstallSourceInfo::class.java,
            String::class.java,
            SigningInfo::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Int::class.javaPrimitiveType!!,
        )
        val ctor = (ctorResult as? AppResult.Success)?.data ?: return null
        val created = runCatchingResult {
            ctor.newInstance(installer, null, installer, installer, installer, PACKAGE_SOURCE_STORE)
                as? InstallSourceInfo
        }
        return (created as? AppResult.Success)?.data
    }

    private fun tryConstructFourArgInstallSource(installer: String): InstallSourceInfo? {
        val ctorResult = reflector.findConstructor(
            InstallSourceInfo::class.java,
            String::class.java,
            SigningInfo::class.java,
            String::class.java,
            String::class.java,
        )
        val ctor = (ctorResult as? AppResult.Success)?.data ?: return null
        val created = runCatchingResult {
            ctor.newInstance(installer, null, installer, installer) as? InstallSourceInfo
        }
        return (created as? AppResult.Success)?.data
    }

    companion object {
        const val DEFAULT_HOST_PACKAGE = "com.modlab.sandbox"
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
        private const val METHOD_INSTALL_PROVIDER = "installProvider"
        private const val METHOD_INSTALL_CONTENT_PROVIDERS = "installContentProviders"
        private const val PACKAGE_SOURCE_STORE = 2
    }
}
