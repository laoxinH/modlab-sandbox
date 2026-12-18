package com.modlab.sandbox.engine.sandbox.path

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.nativeio.SandboxIoConfig
import java.io.File

/**
 * Pure JVM path calculator for ModLab Sandbox storage layout (Android 15+, `arm64-v8a`).
 *
 * Computes deterministic paths under [sandboxRoot] for `app/`, `data/`, `cache/`,
 * `lib/arm64-v8a/`, and `modules/` without Android Framework dependencies.
 */
class SandboxPathLayout(rawSandboxRoot: String) {
    val sandboxRoot: String = normalizeRoot(rawSandboxRoot)

    fun userRoot(userId: Int = VirtualApp.DEFAULT_USER_ID): String {
        requireValidUserId(userId)
        return "$sandboxRoot/users/$userId"
    }

    fun appDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String {
        requireValidCoordinates(userId, packageName)
        return "${userRoot(userId)}/app/$packageName"
    }

    fun baseApkPath(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String =
        "${appDir(userId, packageName)}/base.apk"

    fun splitApkPath(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String, splitName: String): String {
        requireValidSegment(splitName, "splitName")
        return "${appDir(userId, packageName)}/split_$splitName.apk"
    }

    fun dataDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String {
        requireValidCoordinates(userId, packageName)
        return "${userRoot(userId)}/data/$packageName"
    }

    fun deDataDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String {
        requireValidCoordinates(userId, packageName)
        return "${userRoot(userId)}/data_de/$packageName"
    }

    fun cacheDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String {
        requireValidCoordinates(userId, packageName)
        return "${userRoot(userId)}/cache/$packageName"
    }

    fun nativeLibDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String {
        requireValidCoordinates(userId, packageName)
        return "${userRoot(userId)}/lib/$PRIMARY_ABI/$packageName"
    }

    fun externalStorageDir(userId: Int = VirtualApp.DEFAULT_USER_ID): String = "${userRoot(userId)}/external"

    fun externalDataDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String {
        requireValidCoordinates(userId, packageName)
        return "${externalStorageDir(userId)}/Android/data/$packageName"
    }

    fun profilesDir(): String = "$sandboxRoot/profiles"

    fun procCmdlineFile(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String {
        requireValidCoordinates(userId, packageName)
        return "${userRoot(userId)}/proc/$packageName/cmdline"
    }

    fun modulesDir(): String = "$sandboxRoot/modules"

    fun moduleApkPath(modulePackageName: String): String {
        requireValidPackageName(modulePackageName)
        return "${modulesDir()}/$modulePackageName/base.apk"
    }

    fun toSandboxIoConfig(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        hostPid: Int? = null,
        exemptPrefixes: Set<String> = emptySet(),
    ): AppResult<SandboxIoConfig> {
        val validationError = validatePackageName(packageName) ?: validateUserId(userId)
        if (validationError != null) {
            return AppResult.Failure(validationError)
        }
        return AppResult.Success(
            SandboxIoConfig(
                guestPackageName = packageName,
                sandboxRootDir = sandboxRoot,
                guestDataDir = dataDir(userId, packageName),
                guestDeDataDir = deDataDir(userId, packageName),
                guestNativeLibDir = nativeLibDir(userId, packageName),
                guestExternalDataDir = externalDataDir(userId, packageName),
                guestExternalObbDir = externalObbDir(userId, packageName),
                guestExternalStorageDir = externalStorageDir(userId),
                profilesDir = profilesDir(),
                procCmdlineFile = procCmdlineFile(userId, packageName),
                userId = userId,
                hostPid = hostPid,
                exemptPrefixes = exemptPrefixes,
            ),
        )
    }

    private fun requireValidCoordinates(userId: Int, packageName: String) {
        requireValidUserId(userId)
        requireValidPackageName(packageName)
    }

    private fun requireValidUserId(userId: Int) {
        require(userId >= 0) { "userId must be non-negative, got $userId" }
    }

    private fun requireValidPackageName(packageName: String) {
        require(PACKAGE_NAME_REGEX.matches(packageName)) {
            "Invalid Android package name: '$packageName'"
        }
    }

    private fun requireValidSegment(segment: String, field: String) {
        require(SEGMENT_REGEX.matches(segment)) {
            "Invalid path segment for $field: '$segment'"
        }
    }

    companion object {
        const val PRIMARY_ABI = "arm64-v8a"
        const val APP_ICON_FILE_NAME = "icon.png"
        private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
        private val SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")

        fun validatePackageName(packageName: String, field: String = "packageName"): AppError.Validation? =
            if (PACKAGE_NAME_REGEX.matches(packageName)) {
                null
            } else {
                AppError.Validation(
                    field = field,
                    code = "APP_VALID_SANDBOX_PKG",
                    message = "Invalid Android package name: '$packageName'",
                    context = mapOf("value" to packageName),
                )
            }

        fun validateUserId(userId: Int): AppError.Validation? = if (userId >= 0) {
            null
        } else {
            AppError.Validation(
                field = "userId",
                code = "APP_VALID_SANDBOX_USER",
                message = "userId must be non-negative, got $userId",
                context = mapOf("userId" to userId.toString()),
            )
        }

        private fun normalizeRoot(raw: String): String {
            val unixPath = raw.trim().replace('\\', '/')
            require(unixPath.isNotEmpty()) { "sandboxRoot must not be blank" }
            val collapsed = unixPath.replace(Regex("/+"), "/")
            return if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed
        }
    }
}

fun SandboxPathLayout.stagingDir(): String = "$sandboxRoot/staging"

fun SandboxPathLayout.logsDir(): String = "$sandboxRoot/logs"

fun SandboxPathLayout.appIconFile(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): File =
    File(appDir(userId, packageName), SandboxPathLayout.APP_ICON_FILE_NAME)

fun SandboxPathLayout.externalFilesDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String =
    "${externalDataDir(userId, packageName)}/files"

fun SandboxPathLayout.externalCacheDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String =
    "${externalDataDir(userId, packageName)}/cache"

fun SandboxPathLayout.externalObbDir(userId: Int = VirtualApp.DEFAULT_USER_ID, packageName: String): String {
    require(SandboxPathLayout.validateUserId(userId) == null) { "userId must be non-negative, got $userId" }
    require(SandboxPathLayout.validatePackageName(packageName) == null) {
        "Invalid Android package name: '$packageName'"
    }
    return "${externalStorageDir(userId)}/Android/obb/$packageName"
}

fun SandboxPathLayout.guestDirectoriesToProvision(
    userId: Int = VirtualApp.DEFAULT_USER_ID,
    packageName: String,
): List<String> = listOf(
    appDir(userId, packageName),
    dataDir(userId, packageName),
    deDataDir(userId, packageName),
    cacheDir(userId, packageName),
    nativeLibDir(userId, packageName),
    externalDataDir(userId, packageName),
    externalFilesDir(userId, packageName),
    externalCacheDir(userId, packageName),
    externalObbDir(userId, packageName),
    "${profilesDir()}/cur/$userId/$packageName",
    "${profilesDir()}/ref/$userId/$packageName",
)
