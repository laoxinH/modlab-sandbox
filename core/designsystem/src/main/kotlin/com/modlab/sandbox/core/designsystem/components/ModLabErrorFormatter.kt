package com.modlab.sandbox.core.designsystem.components

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError

object ModLabErrorFormatter {
    private const val CODE_MISSING_MODULE_PROP = "ENG_XP_MISSING_MODULE_PROP"
    private const val CODE_UNSUPPORTED_API = "ENG_XP_UNSUPPORTED_API"
    private const val CODE_INVALID_API_VERSION = "ENG_XP_INVALID_API_VERSION"
    private const val CODE_MISSING_ENTRY_CLASS = "ENG_XP_MISSING_ENTRY_CLASS"
    private const val CODE_APK_CORRUPT = "ENG_XP_APK_CORRUPT"
    private const val CODE_APK_UNREADABLE = "ENG_XP_APK_UNREADABLE"

    val MODULE_IMPORT_VALIDATION_CODES: Set<String> = setOf(
        CODE_MISSING_MODULE_PROP,
        CODE_UNSUPPORTED_API,
        CODE_INVALID_API_VERSION,
        CODE_MISSING_ENTRY_CLASS,
        CODE_APK_CORRUPT,
        CODE_APK_UNREADABLE,
    )

    fun isModuleImportValidationError(error: ModLabError): Boolean = error.code in MODULE_IMPORT_VALIDATION_CODES

    fun toFriendlyMessage(error: ModLabError): String = when (error.code) {
        CODE_MISSING_MODULE_PROP ->
            "所选安装包不是有效的 Xposed 模块（未检测到模块配置入口）。如需安装普通应用，请前往「应用」页导入。"

        CODE_UNSUPPORTED_API ->
            "暂不支持该模块的 Xposed API 版本（当前支持现代 API 101–102 及旧版 API 82–93，不支持纯 API 100 模块）。"

        CODE_INVALID_API_VERSION,
        CODE_MISSING_ENTRY_CLASS,
        -> "该模块安装包的配置信息不完整或格式异常，无法识别模块入口。"

        CODE_APK_CORRUPT,
        CODE_APK_UNREADABLE,
        -> "无法读取所选安装包，文件可能已损坏或无权访问。"

        else -> error.message
    }

    fun toSnackbarMessage(error: ModLabError): String = if (isModuleImportValidationError(error)) {
        toFriendlyMessage(error)
    } else {
        "[${error.code}] ${error.message}"
    }

    fun toCategoryTitle(error: ModLabError): String = when (error) {
        is EngineError.Binder -> "跨进程代理异常"
        is EngineError.NativeIo -> "原生文件隔离异常"
        is EngineError.Xposed -> "Xposed 引擎异常"
        is EngineError.Package -> "沙盒安装异常"
        is EngineError.Process -> "沙盒进程异常"
        is AppError.Permission -> "需要系统权限"
        is AppError.Storage -> "存储读写异常"
        is AppError.Validation -> "参数校验未通过"
        is AppError.Unexpected -> "发生意外错误"
    }
}
