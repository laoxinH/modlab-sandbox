package com.modlab.sandbox.sdk.hookdsl

import io.github.libxposed.api.XposedInterface

/**
 * Configuration block for libxposed API 102 hook registration.
 */
class HookConfigScope {
    var priority: Int = XposedInterface.PRIORITY_DEFAULT
    var exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.DEFAULT
    var id: String? = null
}
