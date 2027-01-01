package com.modlab.sandbox.engine.xposed

import dalvik.system.PathClassLoader
import java.io.File

fun interface ModuleClassLoaderFactory {
    fun create(apkPath: String, librarySearchPath: String?, parent: ClassLoader): ClassLoader
}

/**
 * Isolating parent [ClassLoader] for Xposed modules loaded inside an R8-obfuscated host.
 *
 * Exposes ONLY the explicitly allowlisted Xposed API namespaces (`io.github.libxposed.api.*`,
 * `de.robv.android.xposed.*`, `android.content.res.XResources` / `XModuleResources` /
 * `XResForwarder`, `android.app.AndroidAppHelper`, and `external.org.apache.commons.lang3.*`)
 * from the host framework classloader while delegating JDK/Android framework classes to the
 * bootstrap classloader. This prevents parent-first collisions between host R8-obfuscated class
 * names (e.g. `rg1`, `a`, `b`) and identically obfuscated classes inside third-party module APKs.
 */
class ModuleApiFilterClassLoader(
    private val apiParent: ClassLoader,
    bootParent: ClassLoader? = defaultBootClassLoader(),
) : ClassLoader(bootParent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> = if (isAllowedApiClass(name)) {
        apiParent.loadClass(name)
    } else {
        super.loadClass(name, resolve)
    }

    companion object {
        private const val LIBXPOSED_API_PREFIX = "io.github.libxposed.api."
        private const val LEGACY_XPOSED_API_PREFIX = "de.robv.android.xposed."
        private const val XRESOURCES_INNER_PREFIX = "android.content.res.XResources$"
        private const val COMMONS_LANG3_PREFIX = "external.org.apache.commons.lang3."
        private val LEGACY_ANDROID_EXACT_CLASSES = setOf(
            "android.content.res.XResources",
            "android.content.res.XModuleResources",
            "android.content.res.XResForwarder",
            "android.app.AndroidAppHelper",
        )

        internal fun isAllowedApiClass(name: String): Boolean = name.startsWith(LIBXPOSED_API_PREFIX) ||
            name.startsWith(LEGACY_XPOSED_API_PREFIX) ||
            isAllowedLegacyAndroidClass(name) ||
            name.startsWith(COMMONS_LANG3_PREFIX)

        private fun isAllowedLegacyAndroidClass(name: String): Boolean = name in LEGACY_ANDROID_EXACT_CLASSES ||
            name.startsWith(XRESOURCES_INNER_PREFIX)

        private fun defaultBootClassLoader(): ClassLoader? =
            String::class.java.classLoader ?: getSystemClassLoader()?.parent
    }
}

object DefaultModuleClassLoaderFactory : ModuleClassLoaderFactory {
    override fun create(apkPath: String, librarySearchPath: String?, parent: ClassLoader): ClassLoader {
        val apkFile = File(apkPath)
        if (apkFile.isFile && apkFile.canWrite()) {
            apkFile.setReadOnly()
        }
        val effectiveLibPath = buildLibrarySearchPath(apkPath, librarySearchPath)
        val filteredParent = ModuleApiFilterClassLoader(apiParent = parent)
        return PathClassLoader(apkPath, effectiveLibPath, filteredParent)
    }

    internal fun buildLibrarySearchPath(apkPath: String, extraSearchPath: String?): String {
        val parts = linkedSetOf<String>()
        extraSearchPath
            ?.split(File.pathSeparatorChar)
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            ?.forEach(parts::add)
        if (apkPath.isNotBlank()) {
            parts.add("$apkPath!/lib/arm64-v8a")
        }
        return parts.joinToString(File.pathSeparator)
    }
}
