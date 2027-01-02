package com.modlab.sandbox.shortcut

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.modlab.sandbox.core.common.icon.SandboxIconBadgeRenderer
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import java.util.UUID

sealed interface ShortcutPinOutcome {
    data class Requested(val shortcutId: String, val label: String, val requestToken: String) : ShortcutPinOutcome

    data class UpdatedExisting(val shortcutId: String, val label: String) : ShortcutPinOutcome

    data class PermissionRequired(val label: String, val message: String) : ShortcutPinOutcome
}

internal enum class ShortcutPinDecision {
    INVALID_TARGET,
    UPDATE_EXISTING,
    UNSUPPORTED_LAUNCHER,
    PERMISSION_DENIED,
    REQUEST_PIN,
}

/** Creates and updates pinned launcher shortcuts routing through [SandboxShortcutLaunchActivity]. */
object SandboxShortcutPinHelper {
    const val ACTION_LAUNCH_SHORTCUT = "com.modlab.sandbox.action.LAUNCH_SHORTCUT"
    const val ACTION_SHORTCUT_PINNED = "com.modlab.sandbox.action.SHORTCUT_PINNED"
    const val EXTRA_PACKAGE_NAME = "com.modlab.sandbox.extra.PACKAGE_NAME"
    const val EXTRA_USER_ID = "com.modlab.sandbox.extra.USER_ID"
    const val EXTRA_APP_LABEL = "com.modlab.sandbox.extra.APP_LABEL"
    const val EXTRA_DISPLAY_ALIAS = "com.modlab.sandbox.extra.DISPLAY_ALIAS"
    const val EXTRA_ICON_PATH = "com.modlab.sandbox.extra.ICON_PATH"
    const val EXTRA_PIN_TOKEN = "com.modlab.sandbox.extra.PIN_TOKEN"
    const val EXTRA_PIN_LABEL = "com.modlab.sandbox.extra.PIN_LABEL"

    const val CODE_PIN_NOT_SUPPORTED = "APP_SHORTCUT_001"
    const val CODE_PIN_REJECTED = "APP_SHORTCUT_002"
    const val CODE_PIN_INVALID = "APP_SHORTCUT_003"
    private const val SHORTCUT_ID_PREFIX = "modlab_sandbox_"
    private const val PERMISSION_INSTALL_SHORTCUT = "com.android.launcher.permission.INSTALL_SHORTCUT"
    private const val FALLBACK_CORNER_RATIO = 0.24f
    private const val FALLBACK_TEXT_SIZE_RATIO = 0.44f
    private const val FALLBACK_START_COLOR = 0xFF2855B8.toInt()
    private const val FALLBACK_END_COLOR = 0xFF006A6A.toInt()

    fun buildShortcutId(packageName: String, userId: Int): String = "modlab_sandbox_${packageName}_u$userId"

    fun formatShortcutLabel(label: String, displayAlias: String?, userId: Int, fallbackPackage: String): String {
        val normalizedAlias = displayAlias?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedAlias != null) return normalizedAlias
        val base = label.trim().ifBlank { fallbackPackage.trim() }
        return if (userId > VirtualApp.DEFAULT_USER_ID) "$base (分身 $userId)" else base
    }

    internal fun evaluatePinAction(
        packageName: String,
        userId: Int,
        alreadyPinned: Boolean,
        pinSupported: Boolean,
        permissionStatus: ShortcutPinPermissionStatus,
    ): ShortcutPinDecision = when {
        packageName.isBlank() || userId < VirtualApp.DEFAULT_USER_ID -> ShortcutPinDecision.INVALID_TARGET
        alreadyPinned -> ShortcutPinDecision.UPDATE_EXISTING
        !pinSupported -> ShortcutPinDecision.UNSUPPORTED_LAUNCHER
        permissionStatus == ShortcutPinPermissionStatus.DENIED -> ShortcutPinDecision.PERMISSION_DENIED
        else -> ShortcutPinDecision.REQUEST_PIN
    }

    fun isShortcutPinned(context: Context, shortcutId: String): Boolean = runCatching {
        ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
            .any { it.id == shortcutId }
    }.getOrDefault(false)

    /**
     * Silently refreshes icons of all already-pinned ModLab shortcuts after a badge policy change.
     * Returns the number of updated shortcuts, or `0` when none exist or the launcher rejects.
     */
    fun syncPinnedShortcutsBadge(context: Context, badgePolicy: IconBadgePolicy): Int = runCatching {
        val pinned = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
            .filter { it.id.startsWith(SHORTCUT_ID_PREFIX) }
        if (pinned.isEmpty()) return 0
        val updated = pinned.mapNotNull { shortcut ->
            val launchIntent = shortcut.intent
            val pkg = launchIntent.getStringExtra(EXTRA_PACKAGE_NAME)?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val userId = launchIntent.getIntExtra(EXTRA_USER_ID, VirtualApp.DEFAULT_USER_ID)
            val app = VirtualApp(
                packageName = pkg,
                label = launchIntent.getStringExtra(EXTRA_APP_LABEL).orEmpty(),
                versionName = "",
                versionCode = 0L,
                userId = userId,
                displayAlias = launchIntent.getStringExtra(EXTRA_DISPLAY_ALIAS),
                iconPath = launchIntent.getStringExtra(EXTRA_ICON_PATH),
            )
            buildShortcutInfo(context, app, badgePolicy)
        }
        if (updated.isEmpty()) return 0
        ShortcutManagerCompat.updateShortcuts(context, updated)
        updated.size
    }.getOrDefault(0)

    fun requestPinShortcut(
        context: Context,
        app: VirtualApp,
        badgePolicy: IconBadgePolicy,
    ): AppResult<ShortcutPinOutcome> {
        val ctx = mapOf("packageName" to app.packageName, "userId" to app.userId.toString())
        val shortcutId = buildShortcutId(app.packageName, app.userId)
        val label = formatShortcutLabel(app.label, app.displayAlias, app.userId, app.packageName)
        val decision = evaluatePinAction(
            packageName = app.packageName,
            userId = app.userId,
            alreadyPinned = app.packageName.isNotBlank() && isShortcutPinned(context, shortcutId),
            pinSupported = ShortcutManagerCompat.isRequestPinShortcutSupported(context),
            permissionStatus = ShortcutPinPermissionHelper.checkPermissionStatus(context),
        )
        return when (decision) {
            ShortcutPinDecision.INVALID_TARGET -> AppResult.Failure(
                AppError.Validation("virtualApp", CODE_PIN_INVALID, "无法为无效的沙盒应用实例创建桌面快捷方式", context = ctx),
            )

            ShortcutPinDecision.UPDATE_EXISTING -> updateExistingShortcut(context, app, badgePolicy, shortcutId, label)

            ShortcutPinDecision.UNSUPPORTED_LAUNCHER -> AppResult.Failure(
                permissionError(CODE_PIN_NOT_SUPPORTED, "当前系统桌面不支持创建固定快捷方式", ctx),
            )

            ShortcutPinDecision.PERMISSION_DENIED -> AppResult.Success(
                ShortcutPinOutcome.PermissionRequired(
                    label = label,
                    message = "未开启「桌面快捷方式」权限，系统已阻止创建桌面图标。请前往应用权限设置开启后重试。",
                ),
            )

            ShortcutPinDecision.REQUEST_PIN -> dispatchPinRequest(context, app, badgePolicy, shortcutId, label, ctx)
        }
    }

    private fun updateExistingShortcut(
        context: Context,
        app: VirtualApp,
        badgePolicy: IconBadgePolicy,
        shortcutId: String,
        label: String,
    ): AppResult<ShortcutPinOutcome> {
        val ctx = mapOf("packageName" to app.packageName, "userId" to app.userId.toString())
        return runCatchingResult(
            errorMapper = { cause ->
                AppError.Unexpected(cause = cause, message = "更新桌面快捷方式失败: ${cause.message}", context = ctx)
            },
        ) {
            val info = buildShortcutInfo(context, app, badgePolicy)
            ShortcutManagerCompat.updateShortcuts(context, listOf(info))
            ShortcutPinOutcome.UpdatedExisting(shortcutId = shortcutId, label = label)
        }
    }

    private fun dispatchPinRequest(
        context: Context,
        app: VirtualApp,
        badgePolicy: IconBadgePolicy,
        shortcutId: String,
        label: String,
        ctx: Map<String, String>,
    ): AppResult<ShortcutPinOutcome> {
        val token = UUID.randomUUID().toString()
        val requestResult = runCatchingResult(
            errorMapper = { cause ->
                AppError.Unexpected(cause = cause, message = "请求创建桌面快捷方式失败: ${cause.message}", context = ctx)
            },
        ) {
            val callbackIntent = Intent(ACTION_SHORTCUT_PINNED)
                .setPackage(context.packageName)
                .putExtra(EXTRA_PIN_TOKEN, token)
                .putExtra(EXTRA_PIN_LABEL, label)
            val callbackSender = PendingIntent.getBroadcast(
                context,
                shortcutId.hashCode(),
                callbackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).intentSender
            val info = buildShortcutInfo(context, app, badgePolicy)
            ShortcutManagerCompat.requestPinShortcut(context, info, callbackSender)
        }
        return when (requestResult) {
            is AppResult.Failure -> requestResult

            is AppResult.Success -> if (requestResult.data) {
                AppResult.Success(
                    ShortcutPinOutcome.Requested(shortcutId = shortcutId, label = label, requestToken = token),
                )
            } else {
                AppResult.Success(
                    ShortcutPinOutcome.PermissionRequired(
                        label = label,
                        message = "系统桌面未接受创建请求，请在应用权限中检查「桌面快捷方式」是否已允许。",
                    ),
                )
            }
        }
    }

    private fun permissionError(code: String, message: String, context: Map<String, String>): AppError.Permission =
        AppError.Permission(permission = PERMISSION_INSTALL_SHORTCUT, code = code, message = message, context = context)

    private fun buildShortcutInfo(context: Context, app: VirtualApp, badgePolicy: IconBadgePolicy): ShortcutInfoCompat {
        val displayLabel = formatShortcutLabel(app.label, app.displayAlias, app.userId, app.packageName)
        val iconBitmap = SandboxIconMemoryCache.shared.getOrLoad(
            app.iconPath,
            badgePolicy,
            SandboxIconBadgeRenderer.DEFAULT_OUTPUT_SIZE_PX,
        ) ?: createFallbackShortcutBitmap(displayLabel, badgePolicy)

        val launchIntent = Intent(context, SandboxShortcutLaunchActivity::class.java).apply {
            action = ACTION_LAUNCH_SHORTCUT
            putExtra(EXTRA_PACKAGE_NAME, app.packageName)
            putExtra(EXTRA_USER_ID, app.userId)
            putExtra(EXTRA_APP_LABEL, app.label)
            putExtra(EXTRA_DISPLAY_ALIAS, app.displayAlias)
            putExtra(EXTRA_ICON_PATH, app.iconPath)
        }
        return ShortcutInfoCompat.Builder(context, buildShortcutId(app.packageName, app.userId))
            .setShortLabel(displayLabel)
            .setLongLabel(displayLabel)
            .setIcon(IconCompat.createWithBitmap(iconBitmap))
            .setIntent(launchIntent)
            .build()
    }

    private fun createFallbackShortcutBitmap(displayLabel: String, badgePolicy: IconBadgePolicy): Bitmap {
        val size = SandboxIconBadgeRenderer.DEFAULT_OUTPUT_SIZE_PX
        val base = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(base)
            val bounds = RectF(0f, 0f, size.toFloat(), size.toFloat())
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f,
                    0f,
                    size.toFloat(),
                    size.toFloat(),
                    FALLBACK_START_COLOR,
                    FALLBACK_END_COLOR,
                    Shader.TileMode.CLAMP,
                )
            }
            val radius = size * FALLBACK_CORNER_RATIO
            canvas.drawRoundRect(bounds, radius, radius, bgPaint)

            val initial = displayLabel.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "M"
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = size * FALLBACK_TEXT_SIZE_RATIO
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val baseline = bounds.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(initial, bounds.centerX(), baseline, textPaint)
            return SandboxIconBadgeRenderer.render(base, badgePolicy, size)
        } finally {
            base.recycle()
        }
    }
}
