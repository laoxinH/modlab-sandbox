package com.modlab.sandbox.engine.sandbox.persistence

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp

/**
 * Inverted preferences contract allowing `engine:sandbox` to query the active [StealthPolicy]
 * (global or per-app override) without depending on `core:data`.
 */
fun interface StealthPolicyProvider {
    suspend fun getStealthPolicy(): StealthPolicy

    suspend fun getStealthPolicyForApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): StealthPolicy =
        getStealthPolicy()

    suspend fun isNativeIoDebugLogEnabled(): Boolean = false
}
