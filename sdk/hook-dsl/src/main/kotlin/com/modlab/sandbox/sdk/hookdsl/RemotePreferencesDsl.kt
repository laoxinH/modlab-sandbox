package com.modlab.sandbox.sdk.hookdsl

import android.content.SharedPreferences
import io.github.libxposed.api.XposedInterface

/**
 * Safe, zero-dependency `libxposed API 102` `RemotePreferences` read extensions.
 *
 * Wraps `XposedInterface.getRemotePreferences(group)` in defensive error handling so a missing
 * remote group, type mismatch, or framework unavailability degrades cleanly to caller defaults
 * instead of crashing the host guest process.
 */
@Suppress("TooGenericExceptionCaught")
fun XposedInterface.remotePrefsOrNull(group: String): SharedPreferences? {
    if (group.isBlank()) return null
    return try {
        getRemotePreferences(group)
    } catch (_: Throwable) {
        null
    }
}

@Suppress("TooGenericExceptionCaught")
inline fun <T> XposedInterface.withRemotePrefs(group: String, defaultValue: T, block: SharedPreferences.() -> T): T {
    val prefs = remotePrefsOrNull(group) ?: return defaultValue
    return try {
        prefs.block()
    } catch (_: Throwable) {
        defaultValue
    }
}

fun XposedInterface.remoteBoolean(group: String, key: String, defaultValue: Boolean = false): Boolean =
    withRemotePrefs(group, defaultValue) { getBoolean(key, defaultValue) }

fun XposedInterface.remoteString(group: String, key: String, defaultValue: String? = null): String? =
    withRemotePrefs(group, defaultValue) { getString(key, defaultValue) }

fun XposedInterface.remoteNonBlankString(group: String, key: String, defaultValue: String): String =
    remoteString(group, key, null)?.trim()?.takeIf { it.isNotEmpty() } ?: defaultValue

fun XposedInterface.remoteInt(group: String, key: String, defaultValue: Int = 0): Int =
    withRemotePrefs(group, defaultValue) { getInt(key, defaultValue) }

fun XposedInterface.remoteLong(group: String, key: String, defaultValue: Long = 0L): Long =
    withRemotePrefs(group, defaultValue) { getLong(key, defaultValue) }

fun XposedInterface.remoteFloat(group: String, key: String, defaultValue: Float = 0f): Float =
    withRemotePrefs(group, defaultValue) { getFloat(key, defaultValue) }

fun XposedInterface.remoteStringSet(group: String, key: String, defaultValue: Set<String> = emptySet()): Set<String> =
    withRemotePrefs(group, defaultValue) { getStringSet(key, defaultValue) ?: defaultValue }
