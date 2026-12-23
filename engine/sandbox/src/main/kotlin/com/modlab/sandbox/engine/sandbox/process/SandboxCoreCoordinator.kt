package com.modlab.sandbox.engine.sandbox.process

import android.content.Intent
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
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

    fun terminateIsolatedSlot(slotIndex: Int): AppResult<Unit> = AppResult.Success(Unit)

    fun prewarmSlotProcess(slotIndex: Int, packageName: String, userId: Int): PrewarmOutcome =
        PrewarmOutcome(status = PrewarmOutcomeStatus.PREWARMED, elapsedMs = 0L)

    fun isSlotProcessAlive(slotIndex: Int, pid: Int?): Boolean = pid != null && pid > 0

    fun moveSlotTaskToFront(slotIndex: Int): Boolean = false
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
    private val onBeforeTerminateSlot: (Int) -> Unit = {},
    private val isolatedSlotPool: IsolatedSlotPool = IsolatedSlotPool(),
) {
    private val launchOrchestrator = GuestLaunchOrchestrator(
        slotPool = slotPool,
        intentRewriter = intentRewriter,
        processLauncher = processLauncher,
        logger = logger,
        onBeforeTerminateSlot = onBeforeTerminateSlot,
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
    ): AppResult<SlotAllocation> = when (val result = slotPool.acquireSlot(packageName, userId, processName)) {
        is AppResult.Failure -> result

        is AppResult.Success -> {
            launchOrchestrator.terminateStaleCachedSlotIfNeeded(packageName, result.data)
            result
        }
    }

    fun acquireIsolatedComponentSlot(
        packageName: String,
        processName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<IsolatedSlotAllocation> = isolatedSlotPool.acquireSlot(packageName, processName, userId)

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
        isolatedSlotPool.releaseAllByPackage(packageName, userId).forEach { iso ->
            processLauncher.terminateIsolatedSlot(iso.slotIndex)
        }
        if (releasedResult is AppResult.Failure) return releasedResult
        val releasedSlots = (releasedResult as AppResult.Success).data
        if (releasedSlots.isEmpty()) return AppResult.Success(Unit)

        var firstFailure: AppResult.Failure? = null
        for (previous in releasedSlots) {
            onBeforeTerminateSlot(previous.slotIndex)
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
        onBeforeTerminateSlot(slotIndex)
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
        isolatedSlotPool.releaseAll().forEach { iso -> processLauncher.terminateIsolatedSlot(iso.slotIndex) }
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

    suspend fun adoptOrMarkSlotRunning(
        slotIndex: Int,
        packageName: String,
        userId: Int,
        pid: Int,
    ): AppResult<ProcessSlotSnapshot> = slotPool.adoptOrMarkRunning(slotIndex, packageName, userId, pid)

    suspend fun releaseSlot(slotIndex: Int): AppResult<Unit> {
        onBeforeTerminateSlot(slotIndex)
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
