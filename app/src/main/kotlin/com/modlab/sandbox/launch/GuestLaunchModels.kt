package com.modlab.sandbox.launch

import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.VirtualApp

/**
 * Validated immutable payload parsed from an incoming launch splash Intent.
 */
data class GuestLaunchRequest(
    val packageName: String,
    val userId: Int,
    val appLabel: String,
    val displayAlias: String? = null,
    val iconPath: String? = null,
) {
    val displayName: String
        get() = displayAlias?.trim()?.takeIf { it.isNotEmpty() } ?: appLabel.trim().ifBlank { packageName }

    val cloneBadgeLabel: String?
        get() = if (userId > VirtualApp.DEFAULT_USER_ID) "分身 $userId" else null

    val monogramInitial: String
        get() = displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "M"
}

sealed interface GuestLaunchSplashState {
    data class Launching(val phaseMessage: String, val progress: Float = 0.15f) : GuestLaunchSplashState

    data class Failed(val error: ModLabError) : GuestLaunchSplashState
}
