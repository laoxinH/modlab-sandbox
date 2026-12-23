package com.modlab.sandbox.diagnostics

internal data class CrashLogSection(
    val id: String,
    val title: String,
    val body: String,
    val isCritical: Boolean = false,
)

internal enum class CrashLogViewerTab {
    SUMMARY,
    FULL_LOG,
}

internal sealed interface CrashLogViewerUiState {
    data object Loading : CrashLogViewerUiState

    data class Ready(val rawReport: String, val sections: List<CrashLogSection>, val lines: List<String>) :
        CrashLogViewerUiState

    data class Error(val message: String) : CrashLogViewerUiState
}

/**
 * Splits a ModLab launch/crash diagnostic `.txt` report into structured sections for the
 * summary tab while preserving the raw lines for full-text search and export.
 */
internal object CrashLogSectionParser {
    private val SECTION_HEADER_REGEX = Regex("""^---\s*(\d+)\.\s*(.+?)\s*---$""")
    private val CRITICAL_SECTION_NUMBERS = setOf("2", "3", "4", "5", "7")

    fun parse(rawReport: String): List<CrashLogSection> {
        if (rawReport.isBlank()) return emptyList()
        val sections = mutableListOf<CrashLogSection>()
        var currentId = "header"
        var currentTitle = "设备与应用环境"
        var currentCritical = false
        val buffer = StringBuilder()

        fun flush() {
            val content = buffer.toString().trim()
            if (content.isNotEmpty()) {
                sections.add(
                    CrashLogSection(
                        id = currentId,
                        title = currentTitle,
                        body = content,
                        isCritical = currentCritical,
                    ),
                )
            }
            buffer.clear()
        }

        rawReport.lineSequence().forEach { line ->
            val match = SECTION_HEADER_REGEX.matchEntire(line.trim())
            if (match != null) {
                flush()
                val num = match.groupValues[1]
                currentId = "sec_$num"
                currentTitle = localizeSectionTitle(num, match.groupValues[2])
                currentCritical = num in CRITICAL_SECTION_NUMBERS
            } else if (!line.startsWith("========")) {
                buffer.appendLine(line)
            }
        }
        flush()
        return sections
    }

    private fun localizeSectionTitle(number: String, fallback: String): String = when (number) {
        "1" -> "引擎与沙盒状态摘要"
        "2" -> "已捕获的客体 Java/Kotlin 闪退堆栈"
        "3" -> "已捕获的客体 C++ Native 信号崩溃现场"
        "4" -> "系统 Crash 日志缓冲区（全流程 Java/Native）"
        "5" -> "异常退出与静默终止记录（信号 / 低内存 / 冻结 / ANR）"
        "6" -> "沙盒启动与页面生命周期时间线"
        "7" -> "关键异常与错误摘录"
        "8" -> "最近 Xposed 模块日志"
        "9" -> "本 UID 运行日志尾部（Main Logcat）"
        else -> fallback
    }
}
