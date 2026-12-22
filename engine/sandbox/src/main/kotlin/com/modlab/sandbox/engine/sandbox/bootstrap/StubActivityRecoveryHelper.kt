package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.content.Intent
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter

/**
 * Self-healing recovery when a raw `StubActivity$PN` is unexpectedly instantiated because
 * guest code displaced `ActivityThread.mH.mCallback` before `LaunchActivityItem` executed.
 */
internal object StubActivityRecoveryHelper {
    private const val TAG = "StubActivityRecovery"
    internal const val EXTRA_RESEAT_RETRY = "com.modlab.sandbox.extra.RESEAT_RETRY"

    fun recoverIfStubBypassed(
        slotIndex: Int,
        activity: Activity,
        intentRewriter: StubIntentRewriter,
        handlerHolder: SharedActivityThreadHandlerHolder,
        logger: ModLabLogger,
    ): Boolean {
        val sourceIntent = activity.intent
            ?.takeIf { !it.getBooleanExtra(EXTRA_RESEAT_RETRY, false) }
            ?: return false
        val unwrapped = (intentRewriter.unwrapStubIntent(sourceIntent) as? AppResult.Success)?.data
            ?: return false

        val reseated = handlerHolder.current()?.ensureFrontmostCallback() == true
        logger.w(
            TAG,
            "StubActivity instantiated with unrewritten guest envelope; re-seating mH.mCallback and retrying",
            mapOf(
                "slot" to slotIndex.toString(),
                "target" to unwrapped.envelope.targetClassName,
                "reseated" to reseated.toString(),
            ),
        )
        val retryIntent = Intent(sourceIntent).apply {
            putExtra(EXTRA_RESEAT_RETRY, true)
            removeFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION,
            )
        }
        return runCatching {
            activity.startActivity(retryIntent)
            activity.finish()
        }.onFailure { err ->
            logger.e(TAG, "Failed to relaunch recovered StubActivity intent", throwable = err)
        }.isSuccess
    }
}
