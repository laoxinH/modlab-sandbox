package com.modlab.sandbox.installer

import android.content.Intent
import android.content.IntentSender
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.SandboxApkPreview
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.process.SandboxInstallContract

data class SandboxInstallRequest(
    val apkPath: String,
    val splitApkPaths: List<String> = emptyList(),
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val callingPackageName: String = "",
    val cleanupPath: String? = null,
    val statusReceiver: IntentSender? = null,
) {
    companion object {
        fun fromIntent(intent: Intent?): SandboxInstallRequest? {
            val apkPath = intent?.getStringExtra(SandboxInstallContract.EXTRA_APK_PATH)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val userId = intent?.getIntExtra(SandboxInstallContract.EXTRA_USER_ID, VirtualApp.DEFAULT_USER_ID)
                ?: VirtualApp.DEFAULT_USER_ID
            return if (intent == null || apkPath == null || userId < VirtualApp.DEFAULT_USER_ID) {
                null
            } else {
                SandboxInstallRequest(
                    apkPath = apkPath,
                    splitApkPaths = intent.getStringArrayListExtra(SandboxInstallContract.EXTRA_SPLIT_APK_PATHS)
                        ?.filter { it.isNotBlank() }
                        .orEmpty(),
                    userId = userId,
                    callingPackageName = intent.getStringExtra(SandboxInstallContract.EXTRA_CALLING_PACKAGE)
                        ?.trim()
                        .orEmpty(),
                    cleanupPath = intent.getStringExtra(SandboxInstallContract.EXTRA_CLEANUP_PATH)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() },
                    statusReceiver = runCatching {
                        intent.getParcelableExtra(
                            SandboxInstallContract.EXTRA_STATUS_RECEIVER,
                            IntentSender::class.java,
                        )
                    }.getOrNull(),
                )
            }
        }
    }
}

sealed interface SandboxInstallUiState {
    data object Loading : SandboxInstallUiState

    data class ReadyToConfirm(val preview: SandboxApkPreview) : SandboxInstallUiState

    data class Installing(val preview: SandboxApkPreview) : SandboxInstallUiState

    data class Completed(val app: VirtualApp, val wasUpdate: Boolean) : SandboxInstallUiState

    data class Failed(val error: ModLabError) : SandboxInstallUiState
}
