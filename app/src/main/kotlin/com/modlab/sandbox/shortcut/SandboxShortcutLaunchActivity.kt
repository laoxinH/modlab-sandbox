package com.modlab.sandbox.shortcut

import android.app.Activity
import android.content.ActivityNotFoundException
import android.os.Bundle
import android.util.Log
import com.modlab.sandbox.launch.GuestLaunchSplashActivity

/**
 * Lightweight transparent trampoline Activity launched from pinned desktop shortcuts.
 *
 * Validates the target `(packageName, userId)` extras, forwards directly to
 * [GuestLaunchSplashActivity], and finishes immediately without entering Recents.
 */
class SandboxShortcutLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = GuestLaunchSplashActivity.parseLaunchRequest(intent)
        if (request == null) {
            Log.w(TAG, "Ignoring shortcut launch intent with missing or invalid sandbox target")
            finish()
            return
        }

        try {
            val splashIntent = GuestLaunchSplashActivity.createIntent(
                context = this,
                packageName = request.packageName,
                userId = request.userId,
                appLabel = request.appLabel,
                displayAlias = request.displayAlias,
                iconPath = request.iconPath,
            )
            startActivity(splashIntent)
        } catch (ex: ActivityNotFoundException) {
            Log.e(TAG, "Failed to open launch splash for ${request.packageName}", ex)
        } catch (ex: SecurityException) {
            Log.e(TAG, "Security rejection opening launch splash for ${request.packageName}", ex)
        } finally {
            finish()
        }
    }

    companion object {
        private const val TAG = "SandboxShortcutLaunch"
    }
}
