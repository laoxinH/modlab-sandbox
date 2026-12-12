package com.modlab.sandbox.core.model

/**
 * Corner placement for the ModLab sandbox badge composited onto virtual app icons.
 */
enum class IconBadgePosition(val displayName: String) {
    BOTTOM_END("右下角"),
    BOTTOM_START("左下角"),
    ;

    companion object {
        fun fromStoredName(raw: String?): IconBadgePosition = entries.firstOrNull { it.name == raw } ?: BOTTOM_END
    }
}

/**
 * User-configurable policy controlling whether and where the ModLab sandbox badge
 * is composited onto virtual app icons across the app list, Recents, shortcuts, and splash.
 */
data class IconBadgePolicy(val enabled: Boolean = true, val position: IconBadgePosition = IconBadgePosition.BOTTOM_END)
