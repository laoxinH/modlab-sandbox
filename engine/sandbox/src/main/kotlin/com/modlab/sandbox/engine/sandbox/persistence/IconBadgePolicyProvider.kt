package com.modlab.sandbox.engine.sandbox.persistence

import com.modlab.sandbox.core.model.IconBadgePolicy

/**
 * Inverted preferences contract allowing `engine:sandbox` to query the active [IconBadgePolicy]
 * without depending on `core:data`.
 */
fun interface IconBadgePolicyProvider {
    suspend fun getIconBadgePolicy(): IconBadgePolicy
}
