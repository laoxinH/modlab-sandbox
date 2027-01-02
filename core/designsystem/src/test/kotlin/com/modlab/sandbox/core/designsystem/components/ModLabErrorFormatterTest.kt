package com.modlab.sandbox.core.designsystem.components

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.EngineError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModLabErrorFormatterTest {
    @Test
    fun `maps all six module import validation error codes to friendly Chinese messages`() {
        val cases = listOf(
            "ENG_XP_MISSING_MODULE_PROP" to
                "所选安装包不是有效的 Xposed 模块（未检测到模块配置入口）。如需安装普通应用，请前往「应用」页导入。",
            "ENG_XP_UNSUPPORTED_API" to
                "暂不支持该模块的 Xposed API 版本（当前支持现代 API 101–102 及旧版 API 82–93，不支持纯 API 100 模块）。",
            "ENG_XP_INVALID_API_VERSION" to
                "该模块安装包的配置信息不完整或格式异常，无法识别模块入口。",
            "ENG_XP_MISSING_ENTRY_CLASS" to
                "该模块安装包的配置信息不完整或格式异常，无法识别模块入口。",
            "ENG_XP_APK_CORRUPT" to
                "无法读取所选安装包，文件可能已损坏或无权访问。",
            "ENG_XP_APK_UNREADABLE" to
                "无法读取所选安装包，文件可能已损坏或无权访问。",
        )
        for ((code, expected) in cases) {
            val err = EngineError.Xposed(modulePackage = "com.example.mod", code = code, message = "raw English error")
            assertTrue(ModLabErrorFormatter.isModuleImportValidationError(err))
            assertEquals(expected, ModLabErrorFormatter.toFriendlyMessage(err))
            assertEquals(expected, ModLabErrorFormatter.toSnackbarMessage(err))
        }
    }

    @Test
    fun `preserves raw code prefix in snackbar message for non-validation engine errors`() {
        val err = EngineError.Xposed(modulePackage = "com.example.mod", code = "ENG_XP_HOOK_ERR", message = "hook fail")
        assertFalse(ModLabErrorFormatter.isModuleImportValidationError(err))
        assertEquals("hook fail", ModLabErrorFormatter.toFriendlyMessage(err))
        assertEquals("[ENG_XP_HOOK_ERR] hook fail", ModLabErrorFormatter.toSnackbarMessage(err))
    }

    @Test
    fun `localizes all nine error category titles to Chinese`() {
        assertEquals(
            "跨进程代理异常",
            ModLabErrorFormatter.toCategoryTitle(EngineError.Binder("s", "m", code = "B", message = "msg")),
        )
        assertEquals(
            "原生文件隔离异常",
            ModLabErrorFormatter.toCategoryTitle(EngineError.NativeIo("op", code = "N", message = "msg")),
        )
        assertEquals(
            "Xposed 引擎异常",
            ModLabErrorFormatter.toCategoryTitle(EngineError.Xposed("x", code = "X", message = "msg")),
        )
        assertEquals(
            "沙盒安装异常",
            ModLabErrorFormatter.toCategoryTitle(EngineError.Package("p", code = "P", message = "msg")),
        )
        assertEquals(
            "沙盒进程异常",
            ModLabErrorFormatter.toCategoryTitle(EngineError.Process(0, "p", code = "PR", message = "msg")),
        )
        assertEquals(
            "需要系统权限",
            ModLabErrorFormatter.toCategoryTitle(AppError.Permission("perm", code = "PM", message = "msg")),
        )
        assertEquals(
            "存储读写异常",
            ModLabErrorFormatter.toCategoryTitle(AppError.Storage("loc", code = "ST", message = "msg")),
        )
        assertEquals(
            "参数校验未通过",
            ModLabErrorFormatter.toCategoryTitle(AppError.Validation("f", code = "VL", message = "msg")),
        )
        assertEquals(
            "发生意外错误",
            ModLabErrorFormatter.toCategoryTitle(AppError.Unexpected(IllegalStateException("boom"), code = "UN")),
        )
    }
}
