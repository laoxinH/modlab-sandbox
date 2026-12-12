package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.common.DefaultDispatcherProvider
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.appIconFile
import com.modlab.sandbox.engine.sandbox.pkg.AppIconExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lazily attaches cached `icon.png` paths to observed [VirtualApp] instances and schedules
 * one-shot background icon extraction for pre-existing sandbox apps whose `base.apk` is already
 * staged on disk.
 */
@Singleton
class VirtualAppIconHydrator @Inject constructor(
    private val pathLayout: SandboxPathLayout,
    private val iconExtractor: AppIconExtractor,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val hydrationRevision = MutableStateFlow(0L)
    private val attemptedInstances = ConcurrentHashMap.newKeySet<String>()

    val revisionFlow: StateFlow<Long> = hydrationRevision.asStateFlow()

    fun hydrateIcon(app: VirtualApp): VirtualApp {
        val iconFile = pathLayout.appIconFile(app.userId, app.packageName)
        if (iconFile.isFile) {
            return if (app.iconPath == iconFile.absolutePath) app else app.copy(iconPath = iconFile.absolutePath)
        }
        val existingPath = app.iconPath
        if (!existingPath.isNullOrBlank() && File(existingPath).isFile) {
            return app
        }
        scheduleLazyExtraction(app, iconFile)
        return if (app.iconPath == null) app else app.copy(iconPath = null)
    }

    fun resetAttempt(packageName: String, userId: Int) {
        attemptedInstances.remove("$packageName:$userId")
    }

    private fun scheduleLazyExtraction(app: VirtualApp, targetIconFile: File) {
        val baseApk = File(pathLayout.baseApkPath(app.userId, app.packageName))
        if (!baseApk.isFile) return
        if (!attemptedInstances.add(app.instanceKey)) return

        scope.launch {
            val extractedPath = runCatching {
                iconExtractor.extractAndCacheIcon(baseApk.absolutePath, targetIconFile, app.packageName)
            }.onFailure { cause ->
                logger.w(
                    TAG,
                    "Background app icon extraction failed",
                    mapOf("packageName" to app.packageName, "userId" to app.userId.toString()),
                    cause,
                )
            }.getOrNull()
            if (!extractedPath.isNullOrBlank()) {
                hydrationRevision.update { it + 1L }
            }
        }
    }

    companion object {
        private const val TAG = "AppIconHydrator"

        fun noOp(
            pathLayout: SandboxPathLayout,
            dispatchers: DispatcherProvider = DefaultDispatcherProvider,
            logger: ModLabLogger = NoOpModLabLogger,
        ): VirtualAppIconHydrator = VirtualAppIconHydrator(
            pathLayout = pathLayout,
            iconExtractor = AppIconExtractor { _, _, _ -> null },
            dispatchers = dispatchers,
            logger = logger,
        )
    }
}
