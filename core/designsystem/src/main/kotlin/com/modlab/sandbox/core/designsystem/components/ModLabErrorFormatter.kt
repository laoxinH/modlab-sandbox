package com.modlab.sandbox.core.designsystem.components

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError

object ModLabErrorFormatter {
    fun toSnackbarMessage(error: ModLabError): String = "[${error.code}] ${error.message}"

    fun toCategoryTitle(error: ModLabError): String = when (error) {
        is EngineError.Binder -> "Binder Proxy Error"
        is EngineError.NativeIo -> "Native IO Engine Error"
        is EngineError.Xposed -> "Xposed Engine Error"
        is EngineError.Package -> "Sandbox Package Error"
        is EngineError.Process -> "Guest Process Error"
        is AppError.Permission -> "Permission Required"
        is AppError.Storage -> "Storage Error"
        is AppError.Validation -> "Validation Error"
        is AppError.Unexpected -> "Unexpected Error"
    }
}
