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
 * Visual emblem style for the ModLab sandbox corner badge composited onto virtual app icons.
 */
enum class IconBadgeStyle(val displayName: String, val summary: String) {
    HEX_MONOGRAM("六角 M", "品牌六角容器与几何 M"),
    EXPRESSIVE_SHIELD("花瓣盾", "M3 Expressive 柔星隔离盾"),
    TONAL_LAYERS("轻色叠影", "柔和容器色，克制耐看"),
    ;

    companion object {
        fun fromStoredName(raw: String?): IconBadgeStyle = entries.firstOrNull { it.name == raw } ?: HEX_MONOGRAM
    }
}

/**
 * User-configurable policy controlling whether, where, and in which style the ModLab sandbox badge
 * is composited onto virtual app icons across the app list, Recents, shortcuts, and splash.
 */
data class IconBadgePolicy(
    val enabled: Boolean = true,
    val position: IconBadgePosition = IconBadgePosition.BOTTOM_END,
    val style: IconBadgeStyle = IconBadgeStyle.HEX_MONOGRAM,
)
