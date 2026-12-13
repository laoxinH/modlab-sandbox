package com.modlab.sandbox.engine.stealth.proc

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.stealth.path.StealthVirtualCodePath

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

    fun build(
        policy: StealthPolicy,
        guestPackageName: String,
        hostPackageName: String,
        sandboxRoot: String,
        userId: Int,
        virtualCodeDir: String? = null,
    ): StealthProcSpec {
        if (!policy.isProcHidingActive) {
            return StealthProcSpec.DISABLED
        }
        require(guestPackageName.isNotBlank()) { "guestPackageName must not be blank" }
        require(userId >= 0) { "userId must be non-negative, got $userId" }
        val normalizedRoot = StealthVirtualCodePath.normalizePath(sandboxRoot)
        require(normalizedRoot.isNotEmpty()) { "sandboxRoot must not be blank" }

        val effectiveVirtualCodeDir = virtualCodeDir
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

        val virtualLibDir = "$effectiveVirtualCodeDir/lib/arm64"
        val guestStandardDataDir = "/data/user/0/$guestPackageName"
        val guestStandardDeDataDir = "/data/user_de/0/$guestPackageName"
        val guestStandardExternalDataDir = "/storage/emulated/0/Android/data/$guestPackageName"
        val guestStandardExternalObbDir = "/storage/emulated/0/Android/obb/$guestPackageName"

        val basePathRewrites = listOf(
            appDir to effectiveVirtualCodeDir,
            nativeLibDir to virtualLibDir,
            dataDir to guestStandardDataDir,
        )
        val baseReadlinkRewrites = listOf(
            dataDir to guestStandardDataDir,
            deDataDir to guestStandardDeDataDir,
            externalDataDir to guestStandardExternalDataDir,
            externalObbDir to guestStandardExternalObbDir,
            appDir to effectiveVirtualCodeDir,
            nativeLibDir to virtualLibDir,
        )

        return StealthProcSpec(
            enabled = true,
            hideTokens = buildHideTokens(hostPackageName),
            pathRewrites = appendKernelDataMountAliases(basePathRewrites),
            reverseReadlinkRewrites = appendKernelDataMountAliases(baseReadlinkRewrites),
            processShortName = computeProcessShortName(guestPackageName),
            tempFallbackDir = cacheDir,
        )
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
