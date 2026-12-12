package com.modlab.sandbox.feature.diagnostics

import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val LOG_TIMESTAMP_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

internal fun DiagnosticsUiState.withUpdatedXposedLogs(logs: List<XposedLogEntry>): DiagnosticsUiState {
    val validIds = logs.mapTo(mutableSetOf()) { it.id }
    val normalizedExpanded = expandedLogIds.filterTo(mutableSetOf()) { it in validIds }
    return copy(
        xposedLogs = logs,
        expandedLogIds = normalizedExpanded,
    ).recomputeLogView()
}

internal fun DiagnosticsUiState.recomputeLogView(): DiagnosticsUiState {
    val modules = (xposedLogs.map { it.modulePackage } + listOfNotNull(selectedModuleFilter))
        .filter { it.isNotBlank() }
        .distinct()
        .sorted()
    val filtered = filterXposedLogs(
        logs = xposedLogs,
        selectedModuleFilter = selectedModuleFilter,
        minLogLevel = minLogLevel,
        searchQuery = logSearchQuery,
    )
    return copy(
        filteredXposedLogs = filtered,
        availableLogModules = modules,
    )
}

internal fun filterXposedLogs(
    logs: List<XposedLogEntry>,
    selectedModuleFilter: String?,
    minLogLevel: XposedLogLevel,
    searchQuery: String,
): List<XposedLogEntry> {
    val normalizedQuery = searchQuery.trim()
    return logs.filter { entry ->
        matchesModule(entry, selectedModuleFilter) &&
            entry.level.androidPriority >= minLogLevel.androidPriority &&
            matchesSearch(entry, normalizedQuery)
    }
}

internal fun formatLogTimestamp(timestampMs: Long): String =
    LOG_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestampMs))

internal fun formatXposedLogsForClipboard(logs: List<XposedLogEntry>): String = logs.joinToString(separator = "\n") {
    formatSingleLogEntry(it)
}

internal fun shortPackageLabel(packageName: String): String =
    packageName.substringAfterLast('.').ifBlank { packageName }

private fun matchesModule(entry: XposedLogEntry, selectedModuleFilter: String?): Boolean =
    selectedModuleFilter.isNullOrBlank() || entry.modulePackage == selectedModuleFilter

private fun matchesSearch(entry: XposedLogEntry, normalizedQuery: String): Boolean {
    if (normalizedQuery.isEmpty()) return true
    return entry.message.contains(normalizedQuery, ignoreCase = true) ||
        entry.tag.contains(normalizedQuery, ignoreCase = true) ||
        entry.modulePackage.contains(normalizedQuery, ignoreCase = true) ||
        entry.targetPackage.contains(normalizedQuery, ignoreCase = true) ||
        entry.stackTrace?.contains(normalizedQuery, ignoreCase = true) == true
}

private fun formatSingleLogEntry(entry: XposedLogEntry): String = buildString {
    append(formatLogTimestamp(entry.timestampMs))
    append(" [")
    append(entry.level.shortLabel)
    append("] [")
    append(entry.modulePackage)
    if (entry.targetPackage.isNotBlank()) {
        append(" -> ")
        append(entry.targetPackage)
    }
    if (entry.slotIndex >= 0) {
        append(" u${entry.userId}/p${entry.slotIndex}")
    } else if (entry.userId != 0) {
        append(" u${entry.userId}")
    }
    append("] ")
    if (entry.tag.isNotBlank()) {
        append(entry.tag)
        append(": ")
    }
    append(entry.message)
    if (!entry.stackTrace.isNullOrBlank()) {
        append('\n')
        append(entry.stackTrace)
    }
}
