package com.modlab.sandbox.engine.stealth.path

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp

/**
 * Pure-JVM deterministic calculator for spoofed Android `/data/app` guest code paths.
 *
 * Produces realistic Android 15+ virtual install directories (`/data/app/~~virtual==/<pkg>-u<userId>`)
 * and matching Native IO redirect pairs mapping virtual paths back to real sandbox storage.
 */
object StealthVirtualCodePath {
    const val VIRTUAL_APP_ROOT = "/data/app/~~virtual=="
    private const val BASE_APK_NAME = "base.apk"
    private const val NATIVE_LIB_SUBDIR = "lib/arm64"

    fun virtualAppDir(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): String {
        require(packageName.isNotBlank()) { "packageName must not be blank" }
        require(userId >= 0) { "userId must be non-negative, got $userId" }
        return "$VIRTUAL_APP_ROOT/$packageName-u$userId"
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

    internal fun normalizePath(rawPath: String): String {
        val unix = rawPath.trim().replace('\\', '/')
        if (unix.isEmpty()) return ""
        val collapsed = unix.replace(Regex("/+"), "/")
        return if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed
    }
}
