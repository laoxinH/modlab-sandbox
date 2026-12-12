package com.modlab.sandbox.shortcut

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

/** Creates pinned launcher shortcuts routing directly through [SandboxShortcutLaunchActivity]. */
object SandboxShortcutPinHelper {
    const val ACTION_LAUNCH_SHORTCUT = "com.modlab.sandbox.action.LAUNCH_SHORTCUT"
    const val EXTRA_PACKAGE_NAME = "com.modlab.sandbox.extra.PACKAGE_NAME"
    const val EXTRA_USER_ID = "com.modlab.sandbox.extra.USER_ID"
    const val EXTRA_APP_LABEL = "com.modlab.sandbox.extra.APP_LABEL"
    const val EXTRA_DISPLAY_ALIAS = "com.modlab.sandbox.extra.DISPLAY_ALIAS"
    const val EXTRA_ICON_PATH = "com.modlab.sandbox.extra.ICON_PATH"

    const val CODE_PIN_NOT_SUPPORTED = "APP_SHORTCUT_001"
    const val CODE_PIN_REJECTED = "APP_SHORTCUT_002"
    const val CODE_PIN_INVALID = "APP_SHORTCUT_003"
    private const val PERMISSION_INSTALL_SHORTCUT = "com.android.launcher.permission.INSTALL_SHORTCUT"
    private const val FALLBACK_CORNER_RATIO = 0.24f
    private const val FALLBACK_TEXT_SIZE_RATIO = 0.44f
    private const val FALLBACK_START_COLOR = 0xFF2855B8.toInt()
    private const val FALLBACK_END_COLOR = 0xFF006A6A.toInt()

    fun buildShortcutId(packageName: String, userId: Int): String = "modlab_sandbox_${packageName}_u$userId"

    fun formatShortcutLabel(label: String, displayAlias: String?, userId: Int, fallbackPackage: String): String {
        val base = label.trim().ifBlank { fallbackPackage.trim() }
        val normalizedAlias = displayAlias?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            normalizedAlias != null -> "$base ($normalizedAlias)"
            userId > VirtualApp.DEFAULT_USER_ID -> "$base (分身 $userId)"
            else -> base
        }
    }

    fun requestPinShortcut(context: Context, app: VirtualApp, badgePolicy: IconBadgePolicy): AppResult<Unit> {
        val ctx = mapOf("packageName" to app.packageName, "userId" to app.userId.toString())
        if (app.packageName.isBlank() || app.userId < VirtualApp.DEFAULT_USER_ID) {
            return AppResult.Failure(
                AppError.Validation("virtualApp", CODE_PIN_INVALID, "无法为无效的沙盒应用实例创建桌面快捷方式", context = ctx),
            )
        }
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            return AppResult.Failure(permissionError(CODE_PIN_NOT_SUPPORTED, "当前系统桌面不支持创建固定快捷方式", ctx))
        }
        val requestResult = runCatchingResult(
            errorMapper = { cause ->
                AppError.Unexpected(cause = cause, message = "请求创建桌面快捷方式失败: ${cause.message}", context = ctx)
            },
        ) {
            ShortcutManagerCompat.requestPinShortcut(context, buildShortcutInfo(context, app, badgePolicy), null)
        }
        return when (requestResult) {
            is AppResult.Failure -> requestResult

            is AppResult.Success -> if (requestResult.data) {
                AppResult.Success(Unit)
            } else {
                AppResult.Failure(permissionError(CODE_PIN_REJECTED, "系统桌面未接受该快捷方式创建请求，请检查桌面权限设置", ctx))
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
