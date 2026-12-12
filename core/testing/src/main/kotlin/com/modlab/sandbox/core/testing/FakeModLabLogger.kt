package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.common.logging.LogLevel
import com.modlab.sandbox.core.common.logging.LogRecord
import com.modlab.sandbox.core.common.logging.ModLabLogger
import java.util.concurrent.CopyOnWriteArrayList

class FakeModLabLogger : ModLabLogger {
    private val backing = CopyOnWriteArrayList<LogRecord>()

    val records: List<LogRecord>
        get() = backing.toList()

    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        fields: Map<String, String>,
        throwable: Throwable?,
    ) {
        backing += LogRecord(
            level = level,
            tag = tag,
            message = message,
            fields = fields,
            throwable = throwable,
        )
    }

    fun recordsForTag(tag: String): List<LogRecord> = backing.filter { it.tag == tag }

    fun clear() {
        backing.clear()
    }
}
