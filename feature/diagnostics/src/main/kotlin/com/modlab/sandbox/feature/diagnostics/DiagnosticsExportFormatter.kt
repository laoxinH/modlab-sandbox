package com.modlab.sandbox.feature.diagnostics

import com.modlab.sandbox.core.model.XposedLogEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Formats and enriches exported diagnostic JSON reports with optional filtered Xposed module logs
 * without modifying the `engine:api` contract.
 */
internal object DiagnosticsExportFormatter {
    private const val FILTERED_LOG_LIMIT = 50
    private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)
    private val PRETTY_JSON = Json { prettyPrint = true }

    fun suggestedExportFileName(timestampMs: Long = System.currentTimeMillis()): String {
        val formatted = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestampMs))
        return "modlab-diagnostics-$formatted.json"
    }

    fun suggestedLaunchCrashLogFileName(
        packageName: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ): String {
        val formatted = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestampMs))
        val suffix = packageName?.trim()?.takeIf { it.isNotEmpty() }
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (suffix != null) {
            "modlab-crash-$suffix-$formatted.txt"
        } else {
            "modlab-launch-crash-log-$formatted.txt"
        }
    }

    fun enrichExportPayload(rawJson: String, state: DiagnosticsUiState): String {
        if (!state.hasActiveLogFilters) return rawJson
        val root = runCatching { PRETTY_JSON.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return rawJson
        val filteredTail = state.filteredXposedLogs.takeLast(FILTERED_LOG_LIMIT)
        val merged = buildJsonObject {
            for ((key, value) in root) {
                put(key, value)
            }
            put("activeLogFilters", buildFilterSummary(state))
            put("filteredXposedLogCount", state.filteredXposedLogs.size)
            put("filteredXposedLogs", JsonArray(filteredTail.map(::toLogJsonObject)))
        }
        return PRETTY_JSON.encodeToString(JsonObject.serializer(), merged)
    }

    private fun buildFilterSummary(state: DiagnosticsUiState): JsonObject = buildJsonObject {
        state.selectedModuleFilter?.let { put("modulePackage", it) }
        put("minLogLevel", state.minLogLevel.name)
        val query = state.logSearchQuery.trim()
        if (query.isNotEmpty()) {
            put("searchQuery", query)
        }
    }

    private fun toLogJsonObject(entry: XposedLogEntry): JsonObject = buildJsonObject {
        put("timestampMs", entry.timestampMs)
        put("level", entry.level.name)
        put("modulePackage", entry.modulePackage)
        put("targetPackage", entry.targetPackage)
        put("tag", entry.tag)
        put("message", entry.message)
        entry.stackTrace?.let { put("stackTrace", JsonPrimitive(it)) }
    }
}
