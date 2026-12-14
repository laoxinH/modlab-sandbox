package com.modlab.sandbox.engine.sandbox.process

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.DeadObjectException
import android.os.RemoteException
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import kotlinx.coroutines.flow.StateFlow

data class StubLaunchPlan(
    val packageRecord: VirtualPackageRecord,
    val targetComponent: VirtualComponentRecord,
    val allocation: SlotAllocation,
    val stubIntent: Intent,
)

/**
 * Abstraction for starting stub Activities and terminating slot processes; decoupled for JVM unit testing.
 */
interface GuestProcessLauncher {
    fun createTargetActivityIntent(packageName: String, className: String): Intent

    fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit>

    fun startStubActivity(stubIntent: Intent, slotIndex: Int, clearExistingTask: Boolean): AppResult<Unit> =
        startStubActivity(stubIntent, slotIndex)

    fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit>

    fun prewarmSlotProcess(slotIndex: Int, packageName: String, userId: Int): PrewarmOutcome =
        PrewarmOutcome(status = PrewarmOutcomeStatus.PREWARMED, elapsedMs = 0L)

    fun isSlotProcessAlive(slotIndex: Int, pid: Int?): Boolean = pid != null && pid > 0

    fun moveSlotTaskToFront(slotIndex: Int): Boolean = false
}

class AndroidGuestProcessLauncher(private val context: Context) : GuestProcessLauncher {
    override fun createTargetActivityIntent(packageName: String, className: String): Intent =
        Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(packageName, className)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> =
        startStubActivity(stubIntent, slotIndex, clearExistingTask = false)

    override fun startStubActivity(stubIntent: Intent, slotIndex: Int, clearExistingTask: Boolean): AppResult<Unit> =
        runCatchingResult(
            errorMapper = { cause ->
                EngineError.Process(
                    slotIndex = slotIndex,
                    packageName = context.packageName,
                    code = CODE_LAUNCH_ACTIVITY_FAILED,
                    message = "Failed to start StubActivity\$P$slotIndex: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            if (clearExistingTask) {
                stubIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            stubIntent.removeFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            stubIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = runCatching {
                ActivityOptions.makeCustomAnimation(context, android.R.anim.fade_in, android.R.anim.fade_out).toBundle()
            }.getOrNull()
            if (options != null) {
                context.startActivity(stubIntent, options)
            } else {
                context.startActivity(stubIntent)
            }
        }

    override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Process(
                slotIndex = slotIndex,
                packageName = context.packageName,
                code = CODE_KILL_SLOT_FAILED,
                message = "Failed to terminate slot process :p$slotIndex: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val killedPids = mutableSetOf<Int>()
        if (pid != null && pid > 0) {
            android.os.Process.killProcess(pid)
            killedPids.add(pid)
        }
        val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatchingResult
        val expectedProcess = StubComponentNames.fullProcessName(context.packageName, slotIndex)
        am.runningAppProcesses
            ?.filter { it.processName == expectedProcess && it.pid > 0 && it.pid !in killedPids }
            ?.forEach { proc -> android.os.Process.killProcess(proc.pid) }
        finishSlotAppTasks(am, slotIndex)
    }

    @Suppress("TooGenericExceptionCaught")
    override fun prewarmSlotProcess(slotIndex: Int, packageName: String, userId: Int): PrewarmOutcome {
        val authority = StubComponentNames.stubProviderAuthority(context.packageName, slotIndex)
        val uri = Uri.parse("content://$authority")
        val extras = Bundle().apply {
            putString(GuestPrewarmContract.KEY_PACKAGE_NAME, packageName)
            putInt(GuestPrewarmContract.KEY_USER_ID, userId)
        }
        return try {
            val response = context.contentResolver.call(uri, GuestPrewarmContract.METHOD_PREWARM_GUEST, null, extras)
            decodePrewarmResponse(slotIndex, packageName, response)
        } catch (ex: DeadObjectException) {
            deadSlotOutcome(slotIndex, packageName, ex)
        } catch (ex: RemoteException) {
            deadSlotOutcome(slotIndex, packageName, ex)
        } catch (ex: SecurityException) {
            deadSlotOutcome(slotIndex, packageName, ex)
        } catch (ex: Exception) {
            val isDead = ex.cause is DeadObjectException || ex.cause is RemoteException
            if (isDead) {
                deadSlotOutcome(slotIndex, packageName, ex)
            } else {
                PrewarmOutcome(
                    status = PrewarmOutcomeStatus.FAILED,
                    error = EngineError.Process(
                        slotIndex = slotIndex,
                        packageName = packageName,
                        code = GuestPrewarmContract.CODE_PREWARM_FAILED,
                        message = "预热槽位 :p$slotIndex 失败: ${ex.message}",
                        cause = ex,
                    ),
                )
            }
        }
    }

    override fun isSlotProcessAlive(slotIndex: Int, pid: Int?): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return pid != null && pid > 0
        val expectedProcess = StubComponentNames.fullProcessName(context.packageName, slotIndex)
        return am.runningAppProcesses.orEmpty().any { proc ->
            proc.processName == expectedProcess && (pid == null || pid <= 0 || proc.pid == pid)
        }
    }

    override fun moveSlotTaskToFront(slotIndex: Int): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        val matchingTask = am.appTasks.orEmpty().firstOrNull { appTask ->
            matchesSlotAppTask(appTask, slotIndex, requireActivities = true)
        } ?: return false
        return runCatching {
            matchingTask.moveToFront()
            true
        }.getOrDefault(false)
    }

    private fun decodePrewarmResponse(slotIndex: Int, packageName: String, response: Bundle?): PrewarmOutcome {
        if (response == null) return deadSlotOutcome(slotIndex, packageName, null)
        val ok = response.getBoolean(GuestPrewarmContract.KEY_OK, false)
        val elapsedMs = response.getLong(GuestPrewarmContract.KEY_ELAPSED_MS, 0L)
        if (ok) {
            val status = if (response.getBoolean(GuestPrewarmContract.KEY_ALREADY_READY, false)) {
                PrewarmOutcomeStatus.ALREADY_READY
            } else {
                PrewarmOutcomeStatus.PREWARMED
            }
            return PrewarmOutcome(status = status, elapsedMs = elapsedMs)
        }
        val code = response.getString(GuestPrewarmContract.KEY_ERROR_CODE) ?: GuestPrewarmContract.CODE_PREWARM_FAILED
        val message = response.getString(GuestPrewarmContract.KEY_ERROR_MESSAGE) ?: "预热槽位 :p$slotIndex 失败"
        return PrewarmOutcome(
            status = PrewarmOutcomeStatus.FAILED,
            elapsedMs = elapsedMs,
            error = EngineError.Process(
                slotIndex = slotIndex,
                packageName = packageName,
                code = code,
                message = message,
            ),
        )
    }

    private fun deadSlotOutcome(slotIndex: Int, packageName: String, cause: Throwable?): PrewarmOutcome =
        PrewarmOutcome(
            status = PrewarmOutcomeStatus.DEAD_SLOT,
            error = EngineError.Process(
                slotIndex = slotIndex,
                packageName = packageName,
                code = GuestPrewarmContract.CODE_PREWARM_DEAD_SLOT,
                message = "目标槽位 :p$slotIndex 已退出，正在切换至新槽位重试",
                cause = cause,
            ),
        )

    private fun finishSlotAppTasks(am: ActivityManager, slotIndex: Int) {
        am.appTasks?.forEach { appTask ->
            if (matchesSlotAppTask(appTask, slotIndex, requireActivities = false)) {
                runCatching { appTask.finishAndRemoveTask() }
            }
        }
    }

    private fun matchesSlotAppTask(
        appTask: ActivityManager.AppTask,
        slotIndex: Int,
        requireActivities: Boolean,
    ): Boolean {
        val info = runCatching { appTask.taskInfo }.getOrNull() ?: return false
        if (requireActivities && info.numActivities <= 0) return false
        val candidates = listOf(
            info.baseIntent.component?.className,
            info.baseActivity?.className,
            info.topActivity?.className,
        )
        return candidates.any { className ->
            StubComponentNames.parseActivitySlotIndexFromClassName(className) == slotIndex
        }
    }

    companion object {
        const val CODE_LAUNCH_ACTIVITY_FAILED = "ENG_PROC_START_STUB"
        const val CODE_KILL_SLOT_FAILED = "ENG_PROC_KILL_STUB"
    }
}

/**
 * `:core` server-side coordinator orchestrating virtual package lookup, 16-slot process allocation,
 * provider authority mapping, and stub intent rewriting.
 */
class SandboxCoreCoordinator(
    private val packageStore: VirtualPackageStore,
    private val componentResolver: VirtualComponentResolver,
    private val slotPool: ProcessSlotPool,
    private val intentRewriter: StubIntentRewriter,
    private val processLauncher: GuestProcessLauncher,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val onSlotManuallyStopped: (Int) -> Unit = {},
) {
    private val launchOrchestrator = GuestLaunchOrchestrator(
        slotPool = slotPool,
        intentRewriter = intentRewriter,
        processLauncher = processLauncher,
        logger = logger,
    )
    fun observeSlots(): StateFlow<List<ProcessSlotSnapshot>> = slotPool.observeSlots()

    fun activeSlotCount(): Int = slotPool.activeSlotCount()

    fun isPackageRunning(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Boolean {
        val primaryProcess = launchOrchestrator.resolvePrimaryProcessName(packageName, userId, componentResolver)
        return launchOrchestrator.isPrimarySlotAlive(packageName, userId, primaryProcess)
    }

    fun tryBringRunningTaskToFront(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Boolean {
        val primaryProcess = launchOrchestrator.resolvePrimaryProcessName(packageName, userId, componentResolver)
        return launchOrchestrator.tryBringRunningTaskToFront(packageName, userId, primaryProcess)
    }

    fun getSlotProcessName(slotIndex: Int): String? = slotPool.getSlot(slotIndex)?.effectiveProcessName

    fun getSlotSnapshot(slotIndex: Int): ProcessSlotSnapshot? = slotPool.getSlot(slotIndex)

    suspend fun acquireComponentSlot(
        packageName: String,
        processName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<SlotAllocation> = slotPool.acquireSlot(
        packageName = packageName,
        userId = userId,
        processName = processName,
    )

    suspend fun prepareAndLaunchActivity(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        activityClassName: String? = null,
        beforeStartStub: (suspend (Int) -> Unit)? = null,
        onStageChanged: (LaunchStage) -> Unit = {},
        enablePrewarm: Boolean = true,
    ): AppResult<StubLaunchPlan> = when (val pkgResult = packageStore.requirePackage(packageName, userId)) {
        is AppResult.Failure -> pkgResult

        is AppResult.Success -> when (
            val targetResult = resolveTargetActivity(pkgResult.data, activityClassName, userId)
        ) {
            is AppResult.Failure -> targetResult

            is AppResult.Success -> launchOrchestrator.launch(
                pkgRecord = pkgResult.data,
                targetComponent = targetResult.data,
                beforeStartStub = beforeStartStub,
                onStageChanged = onStageChanged,
                enablePrewarm = enablePrewarm,
            )
        }
    }

    suspend fun stopPackage(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        resetCrashLoop: Boolean = true,
    ): AppResult<Unit> {
        val releasedResult = slotPool.releaseAllByPackage(packageName, userId)
        if (releasedResult is AppResult.Failure) return releasedResult
        val releasedSlots = (releasedResult as AppResult.Success).data
        if (releasedSlots.isEmpty()) return AppResult.Success(Unit)

        var firstFailure: AppResult.Failure? = null
        for (previous in releasedSlots) {
            intentRewriter.clearAuthoritiesForSlot(previous.slotIndex)
            if (resetCrashLoop) {
                onSlotManuallyStopped(previous.slotIndex)
            }
            logger.i(
                TAG,
                "Stopping guest package process slot",
                mapOf(
                    "packageName" to packageName,
                    "processName" to previous.effectiveProcessName.orEmpty(),
                    "slot" to previous.slotIndex.toString(),
                ),
            )
            val terminateRes = processLauncher.terminateSlotProcess(previous.slotIndex, previous.pid)
            if (terminateRes is AppResult.Failure && firstFailure == null) {
                firstFailure = terminateRes
            }
        }
        return firstFailure ?: AppResult.Success(Unit)
    }

    suspend fun stopSlot(slotIndex: Int, resetCrashLoop: Boolean = true): AppResult<Unit> {
        val current = slotPool.getSlot(slotIndex)
        return when {
            current == null -> slotPool.releaseSlot(slotIndex)

            current.state == ProcessSlotState.IDLE -> AppResult.Success(Unit)

            else -> when (val releaseResult = slotPool.releaseSlot(slotIndex)) {
                is AppResult.Failure -> releaseResult
                is AppResult.Success -> terminateReleasedSlot(slotIndex, current, resetCrashLoop)
            }
        }
    }

    private fun terminateReleasedSlot(
        slotIndex: Int,
        current: ProcessSlotSnapshot,
        resetCrashLoop: Boolean,
    ): AppResult<Unit> {
        intentRewriter.clearAuthoritiesForSlot(slotIndex)
        if (resetCrashLoop) {
            onSlotManuallyStopped(slotIndex)
        }
        logger.i(
            TAG,
            "Stopping individual guest process slot",
            mapOf(
                "slot" to slotIndex.toString(),
                "packageName" to current.packageName.orEmpty(),
                "processName" to current.effectiveProcessName.orEmpty(),
                "pid" to (current.pid?.toString() ?: "none"),
            ),
        )
        return processLauncher.terminateSlotProcess(slotIndex, current.pid)
    }

    suspend fun stopAllActiveSlots(resetCrashLoop: Boolean = true): AppResult<Int> {
        val activeSlots = slotPool.observeSlots().value.filter { it.state != ProcessSlotState.IDLE }
        if (activeSlots.isEmpty()) return AppResult.Success(0)
        var stoppedCount = 0
        var firstFailure: AppResult.Failure? = null
        for (slot in activeSlots) {
            when (val res = stopSlot(slot.slotIndex, resetCrashLoop = resetCrashLoop)) {
                is AppResult.Success -> stoppedCount++
                is AppResult.Failure -> if (firstFailure == null) firstFailure = res
            }
        }
        return firstFailure ?: AppResult.Success(stoppedCount)
    }

    suspend fun markSlotProcessRunning(slotIndex: Int, pid: Int): AppResult<ProcessSlotSnapshot> =
        slotPool.markRunning(slotIndex, pid)

    suspend fun releaseSlot(slotIndex: Int): AppResult<Unit> {
        intentRewriter.clearAuthoritiesForSlot(slotIndex)
        return slotPool.releaseSlot(slotIndex)
    }

    private fun resolveTargetActivity(
        pkgRecord: VirtualPackageRecord,
        activityClassName: String?,
        userId: Int,
    ): AppResult<VirtualComponentRecord> {
        if (activityClassName.isNullOrBlank()) {
            return componentResolver.resolveLauncherActivity(pkgRecord.packageName, userId)
        }
        val found = componentResolver.resolveComponent(
            packageName = pkgRecord.packageName,
            className = activityClassName,
            kind = VirtualComponentKind.ACTIVITY,
            userId = userId,
        )
        return if (found != null) {
            AppResult.Success(found)
        } else {
            AppResult.Failure(
                EngineError.Package(
                    packageName = pkgRecord.packageName,
                    code = CODE_ACTIVITY_NOT_FOUND,
                    message = "Activity '$activityClassName' not found in virtual package '${pkgRecord.packageName}'",
                ),
            )
        }
    }

    companion object {
        private const val TAG = "CoreCoordinator"
        const val CODE_ACTIVITY_NOT_FOUND = "ENG_PKG_ACTIVITY_NOT_FOUND"
    }
}
