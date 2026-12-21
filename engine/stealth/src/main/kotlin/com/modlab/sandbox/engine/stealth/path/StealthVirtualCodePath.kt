package com.modlab.sandbox.engine.stealth.path

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import java.io.File

/**
 * Single-source-of-truth code paths exposed consistently across `PackageManager`, `LoadedApk`,
 * `/proc/self/maps`, `readlink`, and Native IO rules.
 */
data class VisibleCodePaths(
    val appDir: String,
    val baseApkPath: String,
    val splitApkPaths: List<String>,
    val nativeLibDir: String,
    val usesRealInstallLayout: Boolean,
    val usesRealNativeLibDir: Boolean,
)

/**
 * Pure-JVM deterministic calculator for Android `/data/app` guest code paths.
 *
 * When a matching real host install exists under `/data/app` or `/data/app-private`, exposes the
 * real install layout across all inspection surfaces (keeping the `realNativeLibDirSafe` gate so
 * conflicting native hook libraries are never exposed). Otherwise falls back uniformly to
 * deterministic synthetic `/data/app/~~<token>==/<pkg>-<token>==` paths with matching IO redirects.
 */
object StealthVirtualCodePath {
    const val VIRTUAL_APP_ROOT = "/data/app"
    const val PRIVATE_APP_ROOT = "/data/app-private"
    private const val BASE_APK_NAME = "base.apk"
    private const val DEFAULT_SPLIT_NAME = "split.apk"
    private const val NATIVE_LIB_SUBDIR = "lib/arm64"
    private const val BASE64_URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun isRealInstallPath(rawPath: String): Boolean {
        val normalized = normalizePath(rawPath)
        return normalized.startsWith("$VIRTUAL_APP_ROOT/") || normalized.startsWith("$PRIVATE_APP_ROOT/")
    }

    /**
     * Resolves unified visible code paths across all detection surfaces.
     *
     * Prefers genuine `/data/app` or `/data/app-private` install paths when the APK exists on disk;
     * reuses [realInstallNativeLibDir] only when [realNativeLibDirSafe] is not `false` and the
     * directory passes [dirHasNativeLibs].
     */
    @Suppress("LongParameterList")
    fun resolveVisiblePaths(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        fallbackSplitApkPaths: List<String> = emptyList(),
        realInstallSourceDir: String = "",
        realInstallSplitDirs: List<String> = emptyList(),
        realInstallNativeLibDir: String = "",
        realNativeLibDirSafe: Boolean? = null,
        fileExists: (String) -> Boolean = { path -> File(path).isFile },
        dirHasNativeLibs: (String) -> Boolean = ::defaultDirHasNativeLibs,
    ): VisibleCodePaths {
        val syntheticAppDir = virtualAppDir(packageName, userId)
        val syntheticNativeLibDir = "$syntheticAppDir/$NATIVE_LIB_SUBDIR"
        val normalizedRealSource = normalizePath(realInstallSourceDir)
        val realAppDir = normalizedRealSource.substringBeforeLast('/', "")
        val hasRealSource = normalizedRealSource.isNotEmpty() &&
            isRealInstallPath(normalizedRealSource) &&
            isRealInstallPath(realAppDir) &&
            fileExists(normalizedRealSource)
        if (hasRealSource) {
            val realSplits = realInstallSplitDirs
                .map(::normalizePath)
                .filter { it.isNotEmpty() && fileExists(it) }
            val normalizedRealLib = normalizePath(realInstallNativeLibDir)
            val useRealLib = normalizedRealLib.isNotEmpty() &&
                isRealInstallPath(normalizedRealLib) &&
                realNativeLibDirSafe != false &&
                dirHasNativeLibs(normalizedRealLib)
            return VisibleCodePaths(
                appDir = realAppDir,
                baseApkPath = normalizedRealSource,
                splitApkPaths = realSplits,
                nativeLibDir = if (useRealLib) normalizedRealLib else syntheticNativeLibDir,
                usesRealInstallLayout = true,
                usesRealNativeLibDir = useRealLib,
            )
        }
        val syntheticSplits = fallbackSplitApkPaths.map { splitPath ->
            val fileName = normalizePath(splitPath).substringAfterLast('/').ifBlank { DEFAULT_SPLIT_NAME }
            "$syntheticAppDir/$fileName"
        }
        return VisibleCodePaths(
            appDir = syntheticAppDir,
            baseApkPath = "$syntheticAppDir/$BASE_APK_NAME",
            splitApkPaths = syntheticSplits,
            nativeLibDir = syntheticNativeLibDir,
            usesRealInstallLayout = false,
            usesRealNativeLibDir = false,
        )
    }

    /**
     * Android 15+ install layout: `/data/app/~~<random>==/<pkg>-<random>==/base.apk`.
     *
     * The old literal `~~virtual==` segment was a one-line giveaway for any detector (and for
     * bionic's linker, which could never open the path). Tokens are derived from a stable SHA-256
     * seed so paths remain deterministic across launches while looking like genuine install IDs.
     */
    fun virtualAppDir(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): String {
        require(packageName.isNotBlank()) { "packageName must not be blank" }
        require(userId >= 0) { "userId must be non-negative, got $userId" }
        val installToken = stableToken("$packageName|$userId|install", INSTALL_TOKEN_LENGTH)
        val packageToken = stableToken("$packageName|$userId|package", PACKAGE_TOKEN_LENGTH)
        return "$VIRTUAL_APP_ROOT/~~$installToken==/$packageName-$packageToken=="
    }

    private fun stableToken(seed: String, length: Int): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(seed.toByteArray(Charsets.UTF_8))
        val token = StringBuilder(length)
        var index = 0
        while (token.length < length) {
            val value = digest[index % digest.size].toInt() and 0xFF
            token.append(BASE64_URL_ALPHABET[value and 0x3F])
            index++
        }
        return token.toString()
    }

    fun virtualBaseApkPath(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): String =
        "${virtualAppDir(packageName, userId)}/$BASE_APK_NAME"

    fun virtualNativeLibDir(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): String =
        "${virtualAppDir(packageName, userId)}/$NATIVE_LIB_SUBDIR"

    fun resolveVirtualAppDir(
        policy: StealthPolicy,
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): String? = if (policy.isCodePathSpoofingActive) {
        virtualAppDir(packageName, userId)
    } else {
        null
    }

    /**
     * Generates Native IO redirect pairs strictly for synthetic code/lib prefixes. Real install
     * paths are never redirected back into sandbox storage so `openat`/`stat`/`readlink` remain
     * identical to `/proc/self/maps`.
     */
    fun extraIoRedirectPairs(
        visible: VisibleCodePaths,
        sandboxAppDir: String,
        sandboxNativeLibDir: String,
    ): List<Pair<String, String>> {
        val normalizedApp = normalizePath(sandboxAppDir)
        val normalizedLib = normalizePath(sandboxNativeLibDir)
        return buildList {
            if (!visible.usesRealNativeLibDir && normalizedLib.isNotEmpty()) {
                add(visible.nativeLibDir to normalizedLib)
            }
            if (!visible.usesRealInstallLayout && normalizedApp.isNotEmpty()) {
                add(visible.appDir to normalizedApp)
            }
        }
    }

    fun extraIoRedirectPairs(
        packageName: String,
        userId: Int,
        realAppDir: String,
        realNativeLibDir: String,
    ): List<Pair<String, String>> {
        val virtualApp = virtualAppDir(packageName, userId)
        val virtualLib = virtualNativeLibDir(packageName, userId)
        val normalizedApp = normalizePath(realAppDir)
        val normalizedLib = normalizePath(realNativeLibDir)
        return buildList {
            if (normalizedLib.isNotEmpty()) {
                add(virtualLib to normalizedLib)
            }
            if (normalizedApp.isNotEmpty()) {
                add(virtualApp to normalizedApp)
            }
        }
    }

    fun extraIoRedirectPairs(
        policy: StealthPolicy,
        packageName: String,
        userId: Int,
        realAppDir: String,
        realNativeLibDir: String,
    ): List<Pair<String, String>> = if (policy.isCodePathSpoofingActive) {
        extraIoRedirectPairs(packageName, userId, realAppDir, realNativeLibDir)
    } else {
        emptyList()
    }

    private fun defaultDirHasNativeLibs(dirPath: String): Boolean = runCatching {
        val dir = File(dirPath)
        dir.isDirectory && dir.listFiles()?.any { file -> file.isFile && file.name.endsWith(".so") } == true
    }.getOrDefault(false)

    private const val INSTALL_TOKEN_LENGTH = 13
    private const val PACKAGE_TOKEN_LENGTH = 18

    internal fun normalizePath(rawPath: String): String {
        val unix = rawPath.trim().replace('\\', '/')
        if (unix.isEmpty()) return ""
        val collapsed = unix.replace(Regex("/+"), "/")
        return if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed
    }
}
