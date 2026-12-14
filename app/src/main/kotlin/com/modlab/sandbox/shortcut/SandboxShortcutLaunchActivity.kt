package com.modlab.sandbox.shortcut

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.launch.GuestLaunchSplashActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Lightweight transparent trampoline Activity launched from pinned desktop shortcuts.
 *
 * When the target guest app's primary slot is already running with an active task, immediately
 * brings that task to front without showing the launch splash; otherwise forwards to
 * [GuestLaunchSplashActivity] and finishes without entering Recents.
 */
@AndroidEntryPoint
class SandboxShortcutLaunchActivity : ComponentActivity() {
    @Inject
    lateinit var sandboxAppController: SandboxAppController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = GuestLaunchSplashActivity.parseLaunchRequest(intent)
        if (request == null) {
            Log.w(TAG, "Ignoring shortcut launch intent with missing or invalid sandbox target")
            finish()
            return
        }
        if (sandboxAppController.tryBringRunningTaskToFront(request.packageName, request.userId)) {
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
