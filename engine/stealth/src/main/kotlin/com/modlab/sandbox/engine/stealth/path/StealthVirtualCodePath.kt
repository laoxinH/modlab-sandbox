package com.modlab.sandbox.engine.stealth.path

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp

/**
 * Pure-JVM deterministic calculator for spoofed Android `/data/app` guest code paths.
 *
 * Produces realistic Android 15+ virtual install directories (`/data/app/~~<token>==/<pkg>-<token>==`)
 * and matching Native IO redirect pairs mapping virtual paths back to real sandbox storage.
 */
object StealthVirtualCodePath {
    const val VIRTUAL_APP_ROOT = "/data/app"
    private const val BASE_APK_NAME = "base.apk"
    private const val NATIVE_LIB_SUBDIR = "lib/arm64"
    private const val BASE64_URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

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

    private const val INSTALL_TOKEN_LENGTH = 13
    private const val PACKAGE_TOKEN_LENGTH = 18

    internal fun normalizePath(rawPath: String): String {
        val unix = rawPath.trim().replace('\\', '/')
        if (unix.isEmpty()) return ""
        val collapsed = unix.replace(Regex("/+"), "/")
        return if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed
    }
}
