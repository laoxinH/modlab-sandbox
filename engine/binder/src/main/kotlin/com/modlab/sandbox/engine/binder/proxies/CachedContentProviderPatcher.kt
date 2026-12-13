package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderReflection
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * Sweeps process-wide pre-cached `IContentProvider` handles that were acquired during host
 * process startup before `ActivityManagerProxy` was installed (e.g. `Settings$Global`,
 * `Settings$System`, `Settings$Secure`, `Settings$Config`, OEM `Settings$*` holders, and
 * `ActivityThread.mProviderMap`) and wraps them in-place with [ContentProviderProxy].
 *
 * Without this sweep, early Activity initialization paths on OEM Android 15–17 ROMs (such as
 * HyperOS `PhoneWindow.<init>` calling `Settings.Global.getInt` during `Activity.attach`)
 * invoke raw `ContentProviderProxy.call()` with the guest's `AttributionSource`, causing
 * `SettingsProvider` -> `AppOpsManager.checkPackage` to throw `SecurityException`.
 */
internal object CachedContentProviderPatcher {
    private const val SERVICE_NAME = ContentProviderProxy.SERVICE_NAME
    private const val SETTINGS_CLASS = "android.provider.Settings"
    private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
    private val KNOWN_SETTINGS_SUBCLASSES = listOf(
        "android.provider.Settings\$System",
        "android.provider.Settings\$Secure",
        "android.provider.Settings\$Global",
        "android.provider.Settings\$Config",
    )

    fun patchAll(contentProviderProxy: ContentProviderProxy, hostPackageName: String): Int {
        val wrapFn: (Any) -> Any? = { raw ->
            (contentProviderProxy.wrap(raw) as? AppResult.Success)?.data
        }
        val settingsPatched = patchSettingsClasses(discoverSettingsClasses(), wrapFn)
        val mapPatched = readActivityThreadProviderMap()?.let { map ->
            patchProviderMap(map, hostPackageName, wrapFn)
        } ?: 0
        return settingsPatched + mapPatched
    }

    internal fun patchSettingsClasses(classes: Iterable<Class<*>>, wrapProvider: (Any) -> Any?): Int {
        var patched = 0
        val visitedHolders = java.util.IdentityHashMap<Any, Boolean>()
        for (clazz in classes) {
            clazz.declaredFields
                .asSequence()
                .filter { Modifier.isStatic(it.modifiers) }
                .mapNotNull { field ->
                    runCatching {
                        field.isAccessible = true
                        field.get(null)
                    }.getOrNull()
                }
                .forEach { value ->
                    patched += patchSettingsHolderOrCache(value, visitedHolders, wrapProvider)
                }
        }
        return patched
    }

    internal fun patchProviderMap(providerMap: Map<*, *>, hostPackageName: String, wrapProvider: (Any) -> Any?): Int {
        var patched = 0
        for ((key, record) in providerMap) {
            if (record == null || shouldSkipProviderRecord(key, record, hostPackageName)) {
                continue
            }
            if (wrapFieldInPlace(record, "mProvider", wrapProvider)) {
                patched++
            }
            val holder = readFieldIfPresent(record, "mHolder")
            if (holder != null && wrapFieldInPlace(holder, "provider", wrapProvider)) {
                patched++
            }
        }
        return patched
    }

    private fun patchSettingsHolderOrCache(
        target: Any,
        visitedHolders: java.util.IdentityHashMap<Any, Boolean>,
        wrapProvider: (Any) -> Any?,
    ): Int {
        if (visitedHolders.put(target, true) != null) return 0
        var patched = 0
        if (wrapFieldInPlace(target, "mContentProvider", wrapProvider)) {
            patched++
        }
        val nestedHolder = readFieldIfPresent(target, "mProviderHolder")
        if (nestedHolder != null && visitedHolders.put(nestedHolder, true) == null) {
            if (wrapFieldInPlace(nestedHolder, "mContentProvider", wrapProvider)) {
                patched++
            }
        }
        return patched
    }

    private fun shouldSkipProviderRecord(key: Any?, record: Any, hostPackageName: String): Boolean {
        if (readFieldIfPresent(record, "mLocalProvider") != null) {
            return true
        }
        if (hostPackageName.isBlank()) {
            return false
        }
        val keyAuthority = key?.let { readFieldIfPresent(it, "authority") as? String }
        val names = readFieldIfPresent(record, "mNames") as? Array<*>
        val matchesHostKey = keyAuthority != null && isHostAuthority(keyAuthority, hostPackageName)
        val matchesHostName = names?.any { it is String && isHostAuthority(it, hostPackageName) } == true
        return matchesHostKey || matchesHostName
    }

    private fun isHostAuthority(authority: String, hostPackageName: String): Boolean =
        authority == hostPackageName || authority.startsWith("$hostPackageName.")

    private fun wrapFieldInPlace(target: Any, fieldName: String, wrapProvider: (Any) -> Any?): Boolean {
        val raw = readFieldIfPresent(target, fieldName)
        val wrapped = if (raw != null && !Proxy.isProxyClass(raw.javaClass)) wrapProvider(raw) else null
        return wrapped != null && BinderReflection.setFieldValue(
            target = target,
            clazz = target.javaClass,
            fieldName = fieldName,
            value = wrapped,
            serviceName = SERVICE_NAME,
        ) is AppResult.Success
    }

    private fun readFieldIfPresent(target: Any, fieldName: String): Any? =
        (BinderReflection.getFieldValue(target, target.javaClass, fieldName, SERVICE_NAME) as? AppResult.Success)?.data

    private fun discoverSettingsClasses(): List<Class<*>> {
        val found = LinkedHashSet<Class<*>>()
        val settingsClass = (BinderReflection.findClass(SETTINGS_CLASS, SERVICE_NAME) as? AppResult.Success)?.data
        if (settingsClass != null) {
            found.add(settingsClass)
            runCatching { settingsClass.declaredClasses.forEach { found.add(it) } }
        }
        for (name in KNOWN_SETTINGS_SUBCLASSES) {
            (BinderReflection.findClass(name, SERVICE_NAME) as? AppResult.Success)?.data?.let { found.add(it) }
        }
        return found.toList()
    }

    private fun readActivityThreadProviderMap(): Map<*, *>? {
        val atClass = (BinderReflection.findClass(ACTIVITY_THREAD_CLASS, SERVICE_NAME) as? AppResult.Success)?.data
            ?: return null
        val thread = (
            BinderReflection.invokeMethod(
                target = null,
                clazz = atClass,
                methodName = "currentActivityThread",
                paramTypes = emptyArray(),
                args = emptyArray(),
                serviceName = SERVICE_NAME,
            ) as? AppResult.Success
            )?.data ?: return null
        return (
            BinderReflection.getFieldValue(thread, atClass, "mProviderMap", SERVICE_NAME) as? AppResult.Success
            )?.data as? Map<*, *>
    }
}
