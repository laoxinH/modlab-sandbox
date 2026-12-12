package com.modlab.sandbox.engine.xposed

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.XposedModule
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.util.Properties
import java.util.zip.ZipFile

data class XposedModuleMetadata(
    val minApiVersion: Int,
    val targetApiVersion: Int,
    val staticScope: Boolean,
    val entryClasses: List<String>,
    val defaultScopes: List<String>,
    val properties: Map<String, String> = emptyMap(),
)

data class DiscoveredXposedModule(val module: XposedModule, val metadata: XposedModuleMetadata)

/**
 * Pure JVM parser for libxposed API 102 module metadata (`META-INF/xposed/module.prop`,
 * `java_init.list`, and `scope.list`). Decoupled from Android Framework classes for unit testing.
 */
class XposedModuleMetadataParser {
    fun parseApk(apkFile: File, packageNameHint: String = apkFile.name): AppResult<XposedModuleMetadata> {
        if (!apkFile.isFile || !apkFile.canRead()) {
            return failure(
                modulePackage = packageNameHint,
                code = "ENG_XP_APK_UNREADABLE",
                message = "Module APK does not exist or is unreadable: ${apkFile.path}",
            )
        }
        return try {
            ZipFile(apkFile).use { zip ->
                val propText = readZipEntryText(zip, ENTRY_MODULE_PROP)
                val initText = readZipEntryText(zip, ENTRY_JAVA_INIT)
                val scopeText = readZipEntryText(zip, ENTRY_SCOPE_LIST)
                parseRawContent(propText, initText, scopeText, packageNameHint)
            }
        } catch (ex: IOException) {
            failure(
                modulePackage = packageNameHint,
                code = "ENG_XP_APK_CORRUPT",
                message = "Failed to read module APK archive: ${ex.message}",
                cause = ex,
            )
        }
    }

    fun parseRawContent(
        modulePropText: String?,
        javaInitText: String?,
        scopeListText: String?,
        packageNameHint: String,
    ): AppResult<XposedModuleMetadata> {
        if (modulePropText == null) {
            return failure(
                modulePackage = packageNameHint,
                code = "ENG_XP_MISSING_MODULE_PROP",
                message = "Missing $ENTRY_MODULE_PROP; legacy Xposed API 82 modules are not supported",
            )
        }
        val props = parseProperties(modulePropText)
        val minApi = props[KEY_MIN_API_VERSION]?.toIntOrNull()
        val targetApi = props[KEY_TARGET_API_VERSION]?.toIntOrNull() ?: minApi
        val apiValidation = validateApiVersion(minApi, targetApi, packageNameHint)
        val entryClasses = parseLineList(javaInitText)
        return when {
            apiValidation != null -> apiValidation

            entryClasses.isEmpty() -> failure(
                modulePackage = packageNameHint,
                code = "ENG_XP_MISSING_ENTRY_CLASS",
                message = "Missing or empty $ENTRY_JAVA_INIT in module $packageNameHint",
            )

            else -> AppResult.Success(
                XposedModuleMetadata(
                    minApiVersion = requireNotNull(minApi),
                    targetApiVersion = requireNotNull(targetApi),
                    staticScope = props[KEY_STATIC_SCOPE].equals("true", ignoreCase = true),
                    entryClasses = entryClasses,
                    defaultScopes = parseLineList(scopeListText),
                    properties = props,
                ),
            )
        }
    }

    private fun validateApiVersion(minApi: Int?, targetApi: Int?, packageNameHint: String): AppResult.Failure? = when {
        minApi == null -> failure(
            modulePackage = packageNameHint,
            code = "ENG_XP_INVALID_API_VERSION",
            message = "Missing or non-numeric minApiVersion in $ENTRY_MODULE_PROP",
        )

        minApi < MIN_SUPPORTED_API || minApi > MAX_SUPPORTED_API -> failure(
            modulePackage = packageNameHint,
            code = "ENG_XP_UNSUPPORTED_API",
            message = "Unsupported libxposed minApiVersion=$minApi (supported: $MIN_SUPPORTED_API..$MAX_SUPPORTED_API)",
        )

        targetApi != null && targetApi < MIN_SUPPORTED_API -> failure(
            modulePackage = packageNameHint,
            code = "ENG_XP_UNSUPPORTED_API",
            message = "Unsupported libxposed targetApiVersion=$targetApi (minimum: $MIN_SUPPORTED_API)",
        )

        else -> null
    }

    private fun parseProperties(content: String): Map<String, String> {
        val properties = Properties()
        StringReader(content).use { reader -> properties.load(reader) }
        return buildMap {
            for (name in properties.stringPropertyNames()) {
                put(name.trim(), properties.getProperty(name).trim())
            }
        }
    }

    private fun parseLineList(content: String?): List<String> {
        if (content.isNullOrBlank()) return emptyList()
        return content
            .lineSequence()
            .map { line -> line.substringBefore('#').trim() }
            .filter { line -> line.isNotEmpty() }
            .distinct()
            .toList()
    }

    private fun readZipEntryText(zip: ZipFile, entryPath: String): String? {
        val entry = zip.getEntry(entryPath) ?: return null
        return zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun failure(
        modulePackage: String,
        code: String,
        message: String,
        cause: Throwable? = null,
    ): AppResult.Failure = AppResult.Failure(
        EngineError.Xposed(
            modulePackage = modulePackage,
            code = code,
            message = message,
            cause = cause,
        ),
    )

    companion object {
        const val ENTRY_MODULE_PROP = "META-INF/xposed/module.prop"
        const val ENTRY_JAVA_INIT = "META-INF/xposed/java_init.list"
        const val ENTRY_SCOPE_LIST = "META-INF/xposed/scope.list"

        const val KEY_MIN_API_VERSION = "minApiVersion"
        const val KEY_TARGET_API_VERSION = "targetApiVersion"
        const val KEY_STATIC_SCOPE = "staticScope"
        const val KEY_NAME = "name"
        const val KEY_VERSION = "version"

        const val MIN_SUPPORTED_API = XposedInterface.API_101
        const val MAX_SUPPORTED_API = XposedInterface.API_102
    }
}
