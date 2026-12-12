package com.modlab.sandbox.core.model

/**
 * Severity level for runtime logs forwarded from `libxposed` API 102 modules
 * executing inside guest sandbox processes.
 */
enum class XposedLogLevel(val androidPriority: Int, val shortLabel: String) {
    VERBOSE(androidPriority = 2, shortLabel = "V"),
    DEBUG(androidPriority = 3, shortLabel = "D"),
    INFO(androidPriority = 4, shortLabel = "I"),
    WARN(androidPriority = 5, shortLabel = "W"),
    ERROR(androidPriority = 6, shortLabel = "E"),
    ;

    companion object {
        fun fromAndroidPriority(priority: Int): XposedLogLevel = when {
            priority <= VERBOSE.androidPriority -> VERBOSE
            priority == DEBUG.androidPriority -> DEBUG
            priority == INFO.androidPriority -> INFO
            priority == WARN.androidPriority -> WARN
            else -> ERROR
        }
    }
}

/**
 * Pure JVM domain representation of a single Xposed module runtime log entry
 * collected from a guest process slot and surfaced in host diagnostics.
 */
data class XposedLogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: XposedLogLevel,
    val modulePackage: String,
    val targetPackage: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val slotIndex: Int = -1,
    val tag: String,
    val message: String,
    val stackTrace: String? = null,
)
