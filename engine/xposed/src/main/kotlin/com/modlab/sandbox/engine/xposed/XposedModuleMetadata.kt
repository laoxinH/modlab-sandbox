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
    /** True when parsed from legacy Xposed `assets/xposed_init` (API 82–93) instead of `META-INF/xposed`. */
    val isLegacy: Boolean = false,
)

data class DiscoveredXposedModule(
    val module: XposedModule,
    val metadata: XposedModuleMetadata,
    val metadataError: EngineError.Xposed? = null,
)

/**
 * Pure JVM parser for libxposed API 101–102 module metadata (`META-INF/xposed/module.prop`,
 * `java_init.list`, and `scope.list`) and legacy Xposed API 82–93 modules (`assets/xposed_init`).
 * Decoupled from Android Framework classes for unit testing.
 */
class XposedModuleMetadataParser {
    fun parseApk(apkFile: File, packageNameHint: String = apkFile.name): AppResult<XposedModuleMetadata> {
        if (!apkFile.isFile || !apkFile.canRead()) {
            return failure(
                modulePackage = packageNameHint,
                code = CODE_APK_UNREADABLE,
                message = "Module APK does not exist or is unreadable: ${apkFile.path}",
            )
        }
        return try {
            ZipFile(apkFile).use { zip ->
                val propText = readZipEntryText(zip, ENTRY_MODULE_PROP)
                val initText = readZipEntryText(zip, ENTRY_JAVA_INIT)
                val scopeText = readZipEntryText(zip, ENTRY_SCOPE_LIST)
                val legacyInitText = if (propText == null) readZipEntryText(zip, ENTRY_LEGACY_XPOSED_INIT) else null
                parseRawContent(propText, initText, scopeText, packageNameHint, legacyInitText)
            }
        } catch (ex: IOException) {
            failure(
                modulePackage = packageNameHint,
                code = CODE_APK_CORRUPT,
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
        legacyXposedInitText: String? = null,
    ): AppResult<XposedModuleMetadata> {
        if (modulePropText == null) {
            val legacyEntries = parseLineList(legacyXposedInitText)
            if (legacyEntries.isNotEmpty()) {
                return AppResult.Success(
                    XposedModuleMetadata(
                        minApiVersion = LEGACY_MIN_API_VERSION,
                        targetApiVersion = LEGACY_API_VERSION,
                        staticScope = false,
                        entryClasses = legacyEntries,
                        defaultScopes = emptyList(),
                        properties = emptyMap(),
                        isLegacy = true,
                    ),
                )
            }
            return failure(
                modulePackage = packageNameHint,
                code = CODE_MISSING_MODULE_PROP,
                message = "Missing $ENTRY_MODULE_PROP and non-empty $ENTRY_LEGACY_XPOSED_INIT",
            )
        }
        val props = parseProperties(modulePropText)
        val minApi = props[KEY_MIN_API_VERSION]?.toIntOrNull()
        val rawTargetApi = props[KEY_TARGET_API_VERSION]
        val targetApi = if (rawTargetApi == null) minApi else rawTargetApi.toIntOrNull()
        val apiValidation = validateApiVersion(minApi, targetApi, packageNameHint)
        val entryClasses = parseLineList(javaInitText)
        return when {
            apiValidation != null -> apiValidation

            entryClasses.isEmpty() -> failure(
                modulePackage = packageNameHint,
                code = CODE_MISSING_ENTRY_CLASS,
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
            code = CODE_INVALID_API_VERSION,
            message = "Missing or non-numeric minApiVersion in $ENTRY_MODULE_PROP",
        )

        targetApi == null || targetApi < minApi -> failure(
            modulePackage = packageNameHint,
            code = CODE_INVALID_API_VERSION,
            message = "Invalid libxposed API range in $ENTRY_MODULE_PROP: " +
                "minApiVersion=$minApi, targetApiVersion=$targetApi",
        )

        minApi < MIN_LIBXPOSED_DECLARED_API || minApi > MAX_SUPPORTED_API -> failure(
            modulePackage = packageNameHint,
            code = CODE_UNSUPPORTED_API,
            message = "Unsupported libxposed minApiVersion=$minApi (supported: $MIN_SUPPORTED_API..$MAX_SUPPORTED_API)",
        )

        targetApi < MIN_SUPPORTED_API -> failure(
            modulePackage = packageNameHint,
            code = CODE_UNSUPPORTED_API,
            message = "Unsupported libxposed API range $minApi..$targetApi (framework requires >= $MIN_SUPPORTED_API)",
        )

        else -> null
    }

    private fun parseProperties(content: String): Map<String, String> {
        val properties = Properties()
        StringReader(content.stripUtf8Bom()).use { reader -> properties.load(reader) }
        return buildMap {
            for (name in properties.stringPropertyNames()) {
                val normalizedKey = name.stripUtf8Bom().trim()
                val normalizedVal = properties.getProperty(name).stripUtf8Bom().trim()
                if (normalizedKey.isNotEmpty()) {
                    put(normalizedKey, normalizedVal)
                }
            }
        }
    }

    private fun parseLineList(content: String?): List<String> {
        if (content.isNullOrBlank()) return emptyList()
        return content
            .stripUtf8Bom()
            .lineSequence()
            .map { line -> line.stripUtf8Bom().substringBefore('#').trim() }
            .filter { line -> line.isNotEmpty() }
            .distinct()
            .toList()
    }

    private fun readZipEntryText(zip: ZipFile, entryPath: String): String? {
        val entry = zip.getEntry(entryPath) ?: return null
        return zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }.stripUtf8Bom()
    }

    private fun String.stripUtf8Bom(): String = removePrefix(UTF8_BOM)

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
        private const val UTF8_BOM = "\uFEFF"
        const val CODE_APK_UNREADABLE = "ENG_XP_APK_UNREADABLE"
        const val CODE_APK_CORRUPT = "ENG_XP_APK_CORRUPT"
        const val CODE_MISSING_MODULE_PROP = "ENG_XP_MISSING_MODULE_PROP"
        const val CODE_INVALID_API_VERSION = "ENG_XP_INVALID_API_VERSION"
        const val CODE_UNSUPPORTED_API = "ENG_XP_UNSUPPORTED_API"
        const val CODE_MISSING_ENTRY_CLASS = "ENG_XP_MISSING_ENTRY_CLASS"

        const val ENTRY_LEGACY_XPOSED_INIT = "assets/xposed_init"
        const val ENTRY_MODULE_PROP = "META-INF/xposed/module.prop"
        const val ENTRY_JAVA_INIT = "META-INF/xposed/java_init.list"
        const val ENTRY_SCOPE_LIST = "META-INF/xposed/scope.list"

        const val KEY_MIN_API_VERSION = "minApiVersion"
        const val KEY_TARGET_API_VERSION = "targetApiVersion"
        const val KEY_STATIC_SCOPE = "staticScope"
        const val KEY_NAME = "name"
        const val KEY_VERSION = "version"

        const val MIN_LIBXPOSED_DECLARED_API = 100
        const val MIN_SUPPORTED_API = XposedInterface.API_101
        const val MAX_SUPPORTED_API = XposedInterface.API_102
        const val LEGACY_MIN_API_VERSION = XposedModule.LEGACY_MIN_API_VERSION
        const val LEGACY_API_VERSION = XposedModule.LEGACY_MAX_API_VERSION
    }
}
