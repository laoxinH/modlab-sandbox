package com.modlab.sandbox.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CrashLogSectionParserTest {
    @Test
    fun `parse splits multi-section report into localized cards and flags critical crash sections`() {
        val sample = """
            ============================================================
            ModLab Sandbox Launch & Crash Diagnostic Report
            ============================================================
            Device: Google Pixel 10 Pro XL

            --- 1. Engine & Sandbox Health Summary ---
            HiddenApiExempted: true

            --- 2. Captured Guest Java/Kotlin Crashes (1) ---
            java.lang.UnsatisfiedLinkError: missing native method

            --- 3. Captured Guest C++ Native Signal Crashes (1) ---
            Signal: SIGSEGV (11) | si_code: 1 (SEGV_MAPERR)

            --- 4. Android Crash Logcat Buffer (Full Lifecycle Java & Native) (2 lines) ---
            FATAL EXCEPTION: main

            --- 6. Sandbox Launch & Lifecycle Timeline (1 entries) ---
            BOOTSTRAP_START
        """.trimIndent()

        val sections = CrashLogSectionParser.parse(sample)

        assertEquals(6, sections.size)
        assertEquals("设备与应用环境", sections[0].title)
        assertFalse(sections[0].isCritical)
        assertEquals("引擎与沙盒状态摘要", sections[1].title)
        assertFalse(sections[1].isCritical)
        assertEquals("已捕获的客体 Java/Kotlin 闪退堆栈", sections[2].title)
        assertTrue(sections[2].isCritical)
        assertTrue(sections[2].body.contains("UnsatisfiedLinkError"))
        assertEquals("已捕获的客体 C++ Native 信号崩溃现场", sections[3].title)
        assertTrue(sections[3].isCritical)
        assertTrue(sections[3].body.contains("SIGSEGV"))
        assertEquals("系统 Crash 日志缓冲区（全流程 Java/Native）", sections[4].title)
        assertTrue(sections[4].isCritical)
        assertEquals("沙盒启动与页面生命周期时间线", sections[5].title)
        assertFalse(sections[5].isCritical)
    }

    @Test
    fun `parse highlights section 5 abnormal exit summary as critical card`() {
        val sample = """
            --- 5. System Process Exit Reasons (Native Crash / ANR / Signal) (1) ---
            [沙盒进程异常退出记录 (1)]
            【静默信号终止 (SIGBUS)】 2026-12-23T05:30:00.000Z | com.demo.app (pid=4242, :p0)
              原因: CRASH_NATIVE | 状态/信号: 7(SIGBUS) | 无崩溃堆栈（静默退出）
        """.trimIndent()

        val sections = CrashLogSectionParser.parse(sample)
        assertEquals(1, sections.size)
        assertEquals("异常退出与静默终止记录（信号 / 低内存 / 冻结 / ANR）", sections[0].title)
        assertTrue(sections[0].isCritical)
        assertTrue(sections[0].body.contains("静默信号终止 (SIGBUS)"))
    }
}
