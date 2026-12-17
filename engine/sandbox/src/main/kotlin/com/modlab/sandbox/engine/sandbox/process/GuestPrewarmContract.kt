package com.modlab.sandbox.engine.sandbox.process

import com.modlab.sandbox.core.error.ModLabError

enum class PrewarmOutcomeStatus {
    PREWARMED,
    ALREADY_READY,
    DEAD_SLOT,
    FAILED,
}

data class PrewarmOutcome(val status: PrewarmOutcomeStatus, val elapsedMs: Long = 0L, val error: ModLabError? = null) {
    val isReady: Boolean
        get() = status == PrewarmOutcomeStatus.PREWARMED || status == PrewarmOutcomeStatus.ALREADY_READY
}

/**
 * Shared IPC contract for host-to-guest background slot prewarming via `StubContentProvider$PN.call()`.
 */
object GuestPrewarmContract {
    const val METHOD_PREWARM_GUEST = "com.modlab.sandbox.method.PREWARM_GUEST"
    const val KEY_PACKAGE_NAME = "prewarm_package_name"
    const val KEY_USER_ID = "prewarm_user_id"
    const val KEY_OK = "prewarm_ok"
    const val KEY_ALREADY_READY = "prewarm_already_ready"
    const val KEY_ELAPSED_MS = "prewarm_elapsed_ms"
    const val KEY_ERROR_CODE = "prewarm_error_code"
    const val KEY_ERROR_MESSAGE = "prewarm_error_message"

    const val CODE_PREWARM_FAILED = "ENG_PROC_PREWARM_FAILED"
    const val CODE_PREWARM_TIMEOUT = "ENG_PROC_PREWARM_TIMEOUT"
    const val CODE_PREWARM_DEAD_SLOT = "ENG_PROC_PREWARM_DEAD_SLOT"
    const val CODE_PREWARM_REENTRANT = "ENG_PROC_PREWARM_REENTRANT"
    const val MAIN_THREAD_PREWARM_TIMEOUT_MS = 75_000L
}
