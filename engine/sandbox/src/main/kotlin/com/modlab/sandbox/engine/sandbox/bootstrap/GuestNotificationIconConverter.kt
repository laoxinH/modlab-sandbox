package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import com.modlab.sandbox.engine.binder.proxies.NotificationIconConverter

/**
 * Guest-side [NotificationIconConverter] that rasterizes guest-package `Icon.TYPE_RESOURCE` icons
 * into compact ARGB_8888 bitmap icons using the current guest `Application` resources.
 */
internal object GuestNotificationIconConverter {
    private const val MAX_ICON_SIZE_PX = 96
    private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"

    fun create(): NotificationIconConverter = NotificationIconConverter { icon ->
        convertUsingCurrentApplication(icon)
    }

    private fun convertUsingCurrentApplication(icon: Icon): Icon? = runCatching {
        val app = resolveCurrentApplication() ?: return@runCatching null
        val drawable = app.resources.getDrawable(icon.resId, app.theme) ?: return@runCatching null
        val width = drawable.intrinsicWidth.coerceIn(1, MAX_ICON_SIZE_PX)
        val height = drawable.intrinsicHeight.coerceIn(1, MAX_ICON_SIZE_PX)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        Icon.createWithBitmap(bitmap)
    }.getOrNull()

    private fun resolveCurrentApplication(): Application? = runCatching {
        val threadClass = Class.forName(ACTIVITY_THREAD_CLASS)
        threadClass.getDeclaredMethod("currentApplication").invoke(null) as? Application
    }.getOrNull()
}
