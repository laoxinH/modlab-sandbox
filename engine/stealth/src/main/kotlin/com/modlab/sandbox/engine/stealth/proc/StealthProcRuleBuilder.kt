package com.modlab.sandbox.engine.stealth.proc

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.stealth.path.StealthVirtualCodePath
import com.modlab.sandbox.engine.stealth.path.VisibleCodePaths

/**
 * Pure-JVM configuration snapshot describing `/proc` virtualization, line filtering, path
 * rewriting, `readlink` reverse desanitization, and process short-name spoofing.
 */
data class StealthProcSpec(
    val enabled: Boolean = false,
    val hideTokens: List<String> = emptyList(),
    val pathRewrites: List<Pair<String, String>> = emptyList(),
    val reverseReadlinkRewrites: List<Pair<String, String>> = emptyList(),
    val processShortName: String = "",
    val tempFallbackDir: String = "",
) {
    companion object {
        val DISABLED: StealthProcSpec = StealthProcSpec()
    }
}

/**
 * Pure-JVM builder that translates [StealthPolicy] and sandbox directory coordinates into a
 * deterministic [StealthProcSpec] consumed by `engine:native-io`'s `/proc` virtualizer.
 */
object StealthProcRuleBuilder {
    const val TASK_COMM_MAX_LENGTH = 15

    private const val PRIMARY_ABI = "arm64-v8a"
    private const val MODULES_PATH_TOKEN = "/modlab_sandbox/modules/"
    private val STATIC_HIDE_TOKENS = listOf(
        "libmodlab_io",
        "libmodlab_xposed",
        "liblsplant",
        "libshadowhook",
        "libbytehook",
        "libxdl",
    )

    @Suppress("LongMethod", "LongParameterList") // Path-rule assembly stays centralized so ordering is auditable.
    fun build(
        policy: StealthPolicy,
        guestPackageName: String,
        hostPackageName: String,
        sandboxRoot: String,
        userId: Int,
        virtualCodeDir: String? = null,
        hostSourceDir: String = "",
        hostNativeLibDir: String = "",
        guestSourceDir: String = "",
        guestNativeLibDir: String = "",
        visibleCodePaths: VisibleCodePaths? = null,
    ): StealthProcSpec {
        if (!policy.isProcHidingActive) {
            return StealthProcSpec.DISABLED
        }
        require(guestPackageName.isNotBlank()) { "guestPackageName must not be blank" }
        require(userId >= 0) { "userId must be non-negative, got $userId" }
        val normalizedRoot = StealthVirtualCodePath.normalizePath(sandboxRoot)
        require(normalizedRoot.isNotEmpty()) { "sandboxRoot must not be blank" }

        val effectiveVirtualCodeDir = visibleCodePaths?.appDir
            ?.let(StealthVirtualCodePath::normalizePath)
            ?.takeIf { it.isNotEmpty() }
            ?: virtualCodeDir
                ?.let(StealthVirtualCodePath::normalizePath)
                ?.takeIf { it.isNotEmpty() }
            ?: StealthVirtualCodePath.virtualAppDir(guestPackageName, userId)

        val userRoot = "$normalizedRoot/users/$userId"
        val appDir = "$userRoot/app/$guestPackageName"
        val nativeLibDir = "$userRoot/lib/$PRIMARY_ABI/$guestPackageName"
        val dataDir = "$userRoot/data/$guestPackageName"
        val deDataDir = "$userRoot/data_de/$guestPackageName"
        val externalDataDir = "$userRoot/external/Android/data/$guestPackageName"
        val externalObbDir = "$userRoot/external/Android/obb/$guestPackageName"
        val cacheDir = "$userRoot/cache/$guestPackageName"

        val effectiveGuestSourceDir = visibleCodePaths?.baseApkPath
            ?.takeIf { it.isNotBlank() }
            ?: guestSourceDir
        val effectiveGuestNativeLibDir = visibleCodePaths?.nativeLibDir
            ?.takeIf { it.isNotBlank() }
            ?: guestNativeLibDir
        val virtualLibDir = visibleCodePaths?.nativeLibDir
            ?.takeIf { it.isNotBlank() && !it.startsWith(normalizedRoot) }
            ?: guestNativeLibDir
                .takeIf { it.isNotBlank() && !it.startsWith(normalizedRoot) }
            ?: "$effectiveVirtualCodeDir/lib/arm64"
        val guestStandardDataDir = "/data/user/0/$guestPackageName"
        val guestStandardDeDataDir = "/data/user_de/0/$guestPackageName"
        val guestStandardExternalDataDir = "/storage/emulated/0/Android/data/$guestPackageName"
        val guestStandardExternalObbDir = "/storage/emulated/0/Android/obb/$guestPackageName"

        val hostPathRewrites = buildHostPathRewrites(
            hostPackageName = hostPackageName,
            guestStandardDataDir = guestStandardDataDir,
            guestStandardDeDataDir = guestStandardDeDataDir,
            hostSourceDir = hostSourceDir,
            guestSourceDir = effectiveGuestSourceDir,
            hostNativeLibDir = hostNativeLibDir,
            guestNativeLibDir = effectiveGuestNativeLibDir,
        )

        val basePathRewrites = listOf(
            appDir to effectiveVirtualCodeDir,
            nativeLibDir to virtualLibDir,
            dataDir to guestStandardDataDir,
        ) + hostPathRewrites

        // Host install code (engine APK/libs) is rewritten in maps/mountinfo content so guest
        // mappings keep a coherent, hole-free file name. fd readlink is a different surface: a
        // guest that verifies an open fd's backing certificate must only see fds that really
        // reference the guest APK. Attributing the host engine APK fd to the guest APK path
        // creates a false match backed by the wrong certificate, so host install paths stay
        // out of readlink and only host data-dir fds are relocated.
        val hostDataReadlinkRewrites = buildHostDataDirRewrites(
            hostPackageName = hostPackageName,
            guestStandardDataDir = guestStandardDataDir,
            guestStandardDeDataDir = guestStandardDeDataDir,
        )

        val baseReadlinkRewrites = listOf(
            dataDir to guestStandardDataDir,
            deDataDir to guestStandardDeDataDir,
            externalDataDir to guestStandardExternalDataDir,
            externalObbDir to guestStandardExternalObbDir,
            appDir to effectiveVirtualCodeDir,
            nativeLibDir to virtualLibDir,
        ) + hostDataReadlinkRewrites

        return StealthProcSpec(
            enabled = true,
            hideTokens = buildHideTokens(hostPackageName),
            pathRewrites = appendKernelDataMountAliases(basePathRewrites),
            reverseReadlinkRewrites = appendKernelDataMountAliases(baseReadlinkRewrites),
            processShortName = computeProcessShortName(guestPackageName),
            tempFallbackDir = cacheDir,
        )
    }

    // The guest process also loads the host sandbox engine APK/libs. Those mappings are
    // legitimate for the process, but maps/smaps would otherwise expose
    // `/data/app/.../com.modlab.sandbox...`. Rewrite host install/data paths to the guest
    // real install path in every proc surface. Applying this only to readlink leaves raw
    // maps lines to be removed by the host-package hide token, which creates executable-map
    // holes that APK/env scanners report as unknown exec items.

    /**
     * Data-directory aliases keep the sandbox database/socket fds from advertising the host
     * package name while staying inside a guest-private path shape. Install code paths are
     * intentionally excluded from readlink (see [build]).
     */
    private fun buildHostDataDirRewrites(
        hostPackageName: String,
        guestStandardDataDir: String,
        guestStandardDeDataDir: String,
    ): List<Pair<String, String>> = buildList {
        if (hostPackageName.isBlank()) return@buildList
        add("/data/user/0/$hostPackageName" to guestStandardDataDir)
        add("/data/data/$hostPackageName" to guestStandardDataDir)
        add("/data/user_de/0/$hostPackageName" to guestStandardDeDataDir)
    }

    private fun buildHostPathRewrites(
        hostPackageName: String,
        guestStandardDataDir: String,
        guestStandardDeDataDir: String,
        hostSourceDir: String,
        guestSourceDir: String,
        hostNativeLibDir: String,
        guestNativeLibDir: String,
    ): List<Pair<String, String>> = buildList {
        val hostDataDir = if (hostPackageName.isNotBlank()) "/data/user/0/$hostPackageName" else ""
        val legacyHostDataDir = if (hostPackageName.isNotBlank()) "/data/data/$hostPackageName" else ""
        val hostDeDataDir = if (hostPackageName.isNotBlank()) "/data/user_de/0/$hostPackageName" else ""
        if (hostSourceDir.isNotBlank() && guestSourceDir.isNotBlank()) add(hostSourceDir to guestSourceDir)
        if (hostNativeLibDir.isNotBlank() && guestNativeLibDir.isNotBlank()) add(hostNativeLibDir to guestNativeLibDir)
        if (hostDataDir.isNotBlank()) add(hostDataDir to guestStandardDataDir)
        if (legacyHostDataDir.isNotBlank()) add(legacyHostDataDir to guestStandardDataDir)
        if (hostDeDataDir.isNotBlank()) add(hostDeDataDir to guestStandardDeDataDir)
    }

    /**
     * Android's kernel d_path() frequently renders `/data/user/0/...` mappings as `/data/data/...`
     * in `/proc/self/maps` and `readlink(/proc/self/fd/N)`. Adding the canonical `/data/data/` alias
     * ensures guest APK and native library mappings are rewritten rather than stripped by hideTokens.
     */
    private fun appendKernelDataMountAliases(pairs: List<Pair<String, String>>): List<Pair<String, String>> =
        buildList {
            for ((src, dst) in pairs) {
                add(src to dst)
                if (src.startsWith(USER_ZERO_DATA_PREFIX)) {
                    add("$LEGACY_DATA_PREFIX${src.removePrefix(USER_ZERO_DATA_PREFIX)}" to dst)
                }
            }
        }.distinct()

    private const val USER_ZERO_DATA_PREFIX = "/data/user/0/"
    private const val LEGACY_DATA_PREFIX = "/data/data/"

    fun computeProcessShortName(guestPackageName: String): String {
        val trimmed = guestPackageName.trim()
        return if (trimmed.length <= TASK_COMM_MAX_LENGTH) {
            trimmed
        } else {
            trimmed.takeLast(TASK_COMM_MAX_LENGTH)
        }
    }

    private fun buildHideTokens(hostPackageName: String): List<String> = buildList {
        addAll(STATIC_HIDE_TOKENS)
        val trimmedHost = hostPackageName.trim()
        if (trimmedHost.isNotEmpty()) {
            add(trimmedHost)
        }
        add(MODULES_PATH_TOKEN)
    }.distinct()
}
