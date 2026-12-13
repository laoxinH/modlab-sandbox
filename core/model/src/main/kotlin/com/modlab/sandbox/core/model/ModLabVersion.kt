package com.modlab.sandbox.core.model

/**
 * Single source of truth for ModLab Sandbox release version & Xposed framework identity,
 * shared across runtime engines, IXposedService handshake, diagnostic JSON exports, and UI.
 */
object ModLabVersion {
    const val FRAMEWORK_NAME: String = "ModLab Sandbox"
    const val VERSION_NAME: String = "1.0.0-rc1"
    const val VERSION_CODE: Long = 100L
    const val XPOSED_API_VERSION: Int = 102
}
