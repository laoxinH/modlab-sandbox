package com.modlab.sandbox.engine.binder.proxies

import android.app.Notification
import android.graphics.drawable.Icon
import android.os.Bundle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderReflection

/**
 * Optional guest-process callback that rasterizes a guest-owned `Icon.TYPE_RESOURCE` into a
 * self-contained `Icon.createWithBitmap(...)` so SystemUI never rejects cross-package icon resources.
 */
fun interface NotificationIconConverter {
    fun convertGuestIcon(icon: Icon): Icon?
}

/**
 * Sanitizes guest [Notification] objects before `INotificationManager.enqueueNotificationWithTag`.
 *
 * Android 15-17 SystemUI rejects or fails to inflate `Icon.TYPE_RESOURCE` entries whose resource
 * package is the virtual guest package rather than the host sandbox UID package. Rewriting guest
 * icons to bitmap-backed icons (or a universal `"android"` system resource fallback) prevents
 * `SecurityException`, `IllegalArgumentException`, and `BadParcelableException`.
 */
internal object NotificationSanitizer {
    private const val ANDROID_SYSTEM_PACKAGE = "android"
    private const val FIELD_SMALL_ICON = "mSmallIcon"
    private const val FIELD_LARGE_ICON = "mLargeIcon"
    private const val FIELD_LEGACY_ICON = "icon"
    private const val EXTRA_SMALL_ICON = "android.icon"
    private const val EXTRA_LARGE_ICON = "android.largeIcon"

    fun sanitizeArgs(
        args: Array<Any?>,
        binderContext: BinderContext,
        iconConverter: NotificationIconConverter?,
        fallbackIconFactory: () -> Icon = ::defaultSystemFallbackIcon,
    ): Int {
        var sanitizedCount = 0
        for (arg in args) {
            val notification = arg as? Notification ?: continue
            if (sanitizeNotification(notification, binderContext, iconConverter, fallbackIconFactory)) {
                sanitizedCount++
            }
        }
        return sanitizedCount
    }

    internal fun sanitizeNotification(
        notification: Notification,
        binderContext: BinderContext,
        iconConverter: NotificationIconConverter?,
        fallbackIconFactory: () -> Icon = ::defaultSystemFallbackIcon,
    ): Boolean {
        var modified = false
        val smallIcon = readNotificationIcon(notification, FIELD_SMALL_ICON)
        if (smallIcon != null && isForeignResourceIcon(smallIcon, binderContext.hostPackageName)) {
            val replacement = runCatching { iconConverter?.convertGuestIcon(smallIcon) }.getOrNull()
                ?: fallbackIconFactory()
            if (writeNotificationIcon(notification, FIELD_SMALL_ICON, replacement)) {
                modified = true
            }
        }
        val largeIcon = readNotificationIcon(notification, FIELD_LARGE_ICON)
        if (largeIcon != null && isForeignResourceIcon(largeIcon, binderContext.hostPackageName)) {
            val replacement = runCatching { iconConverter?.convertGuestIcon(largeIcon) }.getOrNull()
            if (writeNotificationIcon(notification, FIELD_LARGE_ICON, replacement)) {
                modified = true
            }
        }
        if (clearLegacyIconField(notification)) {
            modified = true
        }
        if (sanitizeNotificationExtras(notification.extras, binderContext.hostPackageName, iconConverter)) {
            modified = true
        }
        return modified
    }

    internal fun isForeignResourceIcon(icon: Icon, hostPackageName: String): Boolean {
        val type = runCatching { icon.type }.getOrNull() ?: return false
        if (type != Icon.TYPE_RESOURCE) return false
        val resPackage = runCatching { icon.resPackage }.getOrNull().orEmpty()
        return resPackage.isNotEmpty() &&
            resPackage != hostPackageName &&
            resPackage != ANDROID_SYSTEM_PACKAGE
    }

    private fun readNotificationIcon(notification: Notification, fieldName: String): Icon? {
        val result = BinderReflection.getFieldValue(
            target = notification,
            clazz = Notification::class.java,
            fieldName = fieldName,
            serviceName = NotificationManagerProxy.SERVICE_NAME,
        )
        return (result as? AppResult.Success)?.data as? Icon
    }

    private fun writeNotificationIcon(notification: Notification, fieldName: String, replacement: Icon?): Boolean =
        BinderReflection.setFieldValue(
            target = notification,
            clazz = Notification::class.java,
            fieldName = fieldName,
            value = replacement,
            serviceName = NotificationManagerProxy.SERVICE_NAME,
        ) is AppResult.Success

    private fun clearLegacyIconField(notification: Notification): Boolean {
        val current = (
            BinderReflection.getFieldValue(
                target = notification,
                clazz = Notification::class.java,
                fieldName = FIELD_LEGACY_ICON,
                serviceName = NotificationManagerProxy.SERVICE_NAME,
            ) as? AppResult.Success
            )?.data as? Int ?: 0
        if (current == 0) return false
        return BinderReflection.setFieldValue(
            target = notification,
            clazz = Notification::class.java,
            fieldName = FIELD_LEGACY_ICON,
            value = 0,
            serviceName = NotificationManagerProxy.SERVICE_NAME,
        ) is AppResult.Success
    }

    @Suppress("DEPRECATION")
    private fun sanitizeNotificationExtras(
        extras: Bundle?,
        hostPackageName: String,
        iconConverter: NotificationIconConverter?,
    ): Boolean {
        if (extras == null) return false
        var changed = false
        for (key in listOf(EXTRA_SMALL_ICON, EXTRA_LARGE_ICON)) {
            val icon = runCatching { extras.getParcelable(key) as? Icon }.getOrNull() ?: continue
            if (isForeignResourceIcon(icon, hostPackageName)) {
                val converted = runCatching { iconConverter?.convertGuestIcon(icon) }.getOrNull()
                if (converted != null) {
                    extras.putParcelable(key, converted)
                } else {
                    extras.remove(key)
                }
                changed = true
            }
        }
        return changed
    }

    private fun defaultSystemFallbackIcon(): Icon =
        Icon.createWithResource(ANDROID_SYSTEM_PACKAGE, android.R.drawable.sym_def_app_icon)
}
