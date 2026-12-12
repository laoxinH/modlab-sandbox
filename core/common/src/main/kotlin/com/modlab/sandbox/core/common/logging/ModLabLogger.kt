package com.modlab.sandbox.core.common.logging

import android.util.Log

enum class LogLevel(val priority: Int) {
    VERBOSE(Log.VERBOSE),
    DEBUG(Log.DEBUG),
    INFO(Log.INFO),
    WARN(Log.WARN),
    ERROR(Log.ERROR),
}

data class LogRecord(
    val level: LogLevel,
    val tag: String,
    val message: String,
    val fields: Map<String, String> = emptyMap(),
    val throwable: Throwable? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

interface ModLabLogger {
    fun log(
        level: LogLevel,
        tag: String,
        message: String,
        fields: Map<String, String> = emptyMap(),
        throwable: Throwable? = null,
    )

    fun d(tag: String, message: String, fields: Map<String, String> = emptyMap()) {
        log(LogLevel.DEBUG, tag, message, fields)
    }

    fun i(tag: String, message: String, fields: Map<String, String> = emptyMap()) {
        log(LogLevel.INFO, tag, message, fields)
    }

    fun w(tag: String, message: String, fields: Map<String, String> = emptyMap(), throwable: Throwable? = null) {
        log(LogLevel.WARN, tag, message, fields, throwable)
    }

    fun e(tag: String, message: String, fields: Map<String, String> = emptyMap(), throwable: Throwable? = null) {
        log(LogLevel.ERROR, tag, message, fields, throwable)
    }
}

fun formatStructuredMessage(message: String, fields: Map<String, String>): String {
    if (fields.isEmpty()) return message
    val encodedFields = fields.entries
        .sortedBy { it.key }
        .joinToString(separator = " ") { (key, value) -> "$key=$value" }
    return "$message | $encodedFields"
}

class AndroidModLabLogger(
    private val minLevel: LogLevel = LogLevel.DEBUG,
    private val tagPrefix: String = DEFAULT_TAG_PREFIX,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sink: (LogRecord) -> Unit = ::writeToAndroidLog,
) : ModLabLogger {
    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        fields: Map<String, String>,
        throwable: Throwable?,
    ) {
        if (level.priority < minLevel.priority) return
        val normalizedTag = if (tag.startsWith(tagPrefix)) tag else "$tagPrefix:$tag"
        sink(
            LogRecord(
                level = level,
                tag = normalizedTag,
                message = formatStructuredMessage(message, fields),
                fields = fields,
                throwable = throwable,
                timestampMs = clock(),
            ),
        )
    }

    companion object {
        const val DEFAULT_TAG_PREFIX = "ModLab"
    }
}

object NoOpModLabLogger : ModLabLogger {
    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        fields: Map<String, String>,
        throwable: Throwable?,
    ) = Unit
}

private fun writeToAndroidLog(record: LogRecord) {
    when (record.level) {
        LogLevel.VERBOSE -> Log.v(record.tag, record.message, record.throwable)
        LogLevel.DEBUG -> Log.d(record.tag, record.message, record.throwable)
        LogLevel.INFO -> Log.i(record.tag, record.message, record.throwable)
        LogLevel.WARN -> Log.w(record.tag, record.message, record.throwable)
        LogLevel.ERROR -> Log.e(record.tag, record.message, record.throwable)
    }
}
