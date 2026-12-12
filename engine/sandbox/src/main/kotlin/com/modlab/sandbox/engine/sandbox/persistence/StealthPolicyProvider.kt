package com.modlab.sandbox.engine.sandbox.persistence

import com.modlab.sandbox.core.model.StealthPolicy

/**
 * Inverted preferences contract allowing `engine:sandbox` to query the active [StealthPolicy]
 * without depending on `core:data`.
 */
fun interface StealthPolicyProvider {
    suspend fun getStealthPolicy(): StealthPolicy
}
