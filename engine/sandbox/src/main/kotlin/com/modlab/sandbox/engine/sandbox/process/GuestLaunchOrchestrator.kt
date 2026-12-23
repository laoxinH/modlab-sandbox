package com.modlab.sandbox.engine.sandbox.process

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import kotlinx.coroutines.delay

/**
 * Orchestrates two-stage cold-start launch (`PREPARING_ENVIRONMENT` -> background `PREWARMING_PROCESS`
 * via `StubContentProvider$PN` -> instant `STARTING_ACTIVITY`), hot-slot fast-path bypass, and
 * single-retry recovery when a stale/exiting slot returns [PrewarmOutcomeStatus.DEAD_SLOT].
 */
internal class GuestLaunchOrchestrator(
    private val slotPool: ProcessSlotPool,
    private val intentRewriter: StubIntentRewriter,
    private val processLauncher: GuestProcessLauncher,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val onBeforeTerminateSlot: (Int) -> Unit = {},
) {
    private sealed interface PrewarmStepResult {
        data object Proceed : PrewarmStepResult

        data object RetryNextSlot : PrewarmStepResult

        data class Abort(val failure: AppResult.Failure) : PrewarmStepResult
    }

    fun resolvePrimaryProcessName(
        packageName: String,
        userId: Int,
        componentResolver: VirtualComponentResolver,
    ): String {
        val launcherProcess = (componentResolver.resolveLauncherActivity(packageName, userId) as? AppResult.Success)
            ?.data
            ?.processName
        return ProcessSlotPool.normalizeProcessName(packageName, launcherProcess)
    }

    fun isPrimarySlotAlive(packageName: String, userId: Int, primaryProcess: String): Boolean {
        val slot = slotPool.findSlot(packageName, userId, processName = primaryProcess) ?: return false
        return slot.state != ProcessSlotState.RUNNING || processLauncher.isSlotProcessAlive(slot.slotIndex, slot.pid)
    }

    fun tryBringRunningTaskToFront(packageName: String, userId: Int, primaryProcess: String): Boolean {
        val slot = slotPool.findSlot(packageName, userId, processName = primaryProcess)
        val isHot = slot != null &&
            slot.state == ProcessSlotState.RUNNING &&
            processLauncher.isSlotProcessAlive(slot.slotIndex, slot.pid)
        if (!isHot) return false
        val moved = processLauncher.moveSlotTaskToFront(slot.slotIndex)
        if (moved) {
            logger.i(
                TAG,
                "Brought hot running guest task to front without relaunch",
                mapOf(
                    "packageName" to packageName,
                    "userId" to userId.toString(),
                    "slot" to slot.slotIndex.toString(),
                ),
            )
        }
        return moved
    }

    suspend fun launch(
        pkgRecord: VirtualPackageRecord,
        targetComponent: VirtualComponentRecord,
        beforeStartStub: (suspend (Int) -> Unit)?,
        onStageChanged: (LaunchStage) -> Unit,
        enablePrewarm: Boolean,
    ): AppResult<StubLaunchPlan> {
        onStageChanged(LaunchStage.PREPARING_ENVIRONMENT)
        val targetProcess = ProcessSlotPool.normalizeProcessName(pkgRecord.packageName, targetComponent.processName)
        val excludedSlots = linkedSetOf<Int>()
        var attempts = 0
        var finalResult: AppResult<StubLaunchPlan>? = null

        while (attempts <= MAX_DEAD_SLOT_RETRIES && finalResult == null) {
            val slotResult =
                acquireLiveOrFreshSlot(pkgRecord.packageName, pkgRecord.userId, targetProcess, excludedSlots)
            if (slotResult is AppResult.Failure) {
                finalResult = slotResult
                break
            }
            val allocation = (slotResult as AppResult.Success).data
            terminateStaleCachedSlotIfNeeded(pkgRecord.packageName, allocation)
            registerPackageProviders(pkgRecord, allocation.slotIndex)
            beforeStartStub?.invoke(allocation.slotIndex)

            when (val step = evaluatePrewarmStep(pkgRecord, allocation, enablePrewarm, attempts, onStageChanged)) {
                PrewarmStepResult.Proceed -> {
                    finalResult = resumeOrDispatchStubActivity(pkgRecord, targetComponent, allocation, onStageChanged)
                }

                PrewarmStepResult.RetryNextSlot -> {
                    cleanupDeadSlot(allocation.slotIndex)
                    excludedSlots.add(allocation.slotIndex)
                    attempts++
                    onStageChanged(LaunchStage.PREPARING_ENVIRONMENT)
                }

                is PrewarmStepResult.Abort -> finalResult = step.failure
            }
        }
        return finalResult ?: AppResult.Failure(
            EngineError.Process(
                slotIndex = null,
                packageName = pkgRecord.packageName,
                code = GuestPrewarmContract.CODE_PREWARM_DEAD_SLOT,
                message = "无法分配健康沙盒槽位",
            ),
        )
    }

    private suspend fun evaluatePrewarmStep(
        pkgRecord: VirtualPackageRecord,
        allocation: SlotAllocation,
        enablePrewarm: Boolean,
        attempt: Int,
        onStageChanged: (LaunchStage) -> Unit,
    ): PrewarmStepResult {
        if (!enablePrewarm || isHotRunningSlot(allocation)) return PrewarmStepResult.Proceed
        onStageChanged(LaunchStage.PREWARMING_PROCESS)
        val outcome = processLauncher.prewarmSlotProcess(
            slotIndex = allocation.slotIndex,
            packageName = pkgRecord.packageName,
            userId = pkgRecord.userId,
        )
        return when (outcome.status) {
            PrewarmOutcomeStatus.PREWARMED,
            PrewarmOutcomeStatus.ALREADY_READY,
            -> PrewarmStepResult.Proceed

            PrewarmOutcomeStatus.DEAD_SLOT -> handleDeadSlotOutcome(pkgRecord, allocation, outcome, attempt)

            PrewarmOutcomeStatus.FAILED -> {
                rollbackAllocation(allocation)
                PrewarmStepResult.Abort(
                    AppResult.Failure(
                        outcome.error ?: EngineError.Process(
                            slotIndex = allocation.slotIndex,
                            packageName = pkgRecord.packageName,
                            code = GuestPrewarmContract.CODE_PREWARM_FAILED,
                            message = "沙盒预热失败，请重试或查看诊断日志",
                        ),
                    ),
                )
            }
        }
    }

    private suspend fun handleDeadSlotOutcome(
        pkgRecord: VirtualPackageRecord,
        allocation: SlotAllocation,
        outcome: PrewarmOutcome,
        attempt: Int,
    ): PrewarmStepResult {
        logger.w(
            TAG,
            "Dead or exiting slot detected during prewarm; retrying on clean slot",
            mapOf(
                "packageName" to pkgRecord.packageName,
                "deadSlot" to allocation.slotIndex.toString(),
                "attempt" to attempt.toString(),
            ),
        )
        if (attempt < MAX_DEAD_SLOT_RETRIES) return PrewarmStepResult.RetryNextSlot
        cleanupDeadSlot(allocation.slotIndex)
        return PrewarmStepResult.Abort(
            AppResult.Failure(
                outcome.error ?: EngineError.Process(
                    slotIndex = allocation.slotIndex,
                    packageName = pkgRecord.packageName,
                    code = GuestPrewarmContract.CODE_PREWARM_DEAD_SLOT,
                    message = "目标沙盒进程槽连续异常退出，请稍后重试",
                ),
            ),
        )
    }

    private suspend fun acquireLiveOrFreshSlot(
        packageName: String,
        userId: Int,
        targetProcess: String,
        excludedSlots: MutableSet<Int>,
    ): AppResult<SlotAllocation> {
        val initial = slotPool.acquireSlot(packageName, userId, targetProcess, excludedSlots)
        val allocation = (initial as? AppResult.Success)?.data
        val isDeadReuse = allocation != null && allocation.reused && isZombieSlot(allocation.slotIndex)
        return if (isDeadReuse && allocation != null) {
            logger.w(
                TAG,
                "Reused slot process is no longer alive; releasing zombie slot before relaunch",
                mapOf("packageName" to packageName, "slot" to allocation.slotIndex.toString()),
            )
            cleanupDeadSlot(allocation.slotIndex)
            excludedSlots.add(allocation.slotIndex)
            slotPool.acquireSlot(packageName, userId, targetProcess, excludedSlots)
        } else {
            initial
        }
    }

    private fun isZombieSlot(slotIndex: Int): Boolean {
        val snapshot = slotPool.getSlot(slotIndex) ?: return false
        return snapshot.state == ProcessSlotState.RUNNING &&
            !processLauncher.isSlotProcessAlive(slotIndex, snapshot.pid)
    }

    private fun isHotRunningSlot(allocation: SlotAllocation): Boolean {
        if (!allocation.reused) return false
        val snapshot = slotPool.getSlot(allocation.slotIndex) ?: return false
        return snapshot.state == ProcessSlotState.RUNNING &&
            processLauncher.isSlotProcessAlive(allocation.slotIndex, snapshot.pid)
    }

    private suspend fun resumeOrDispatchStubActivity(
        pkgRecord: VirtualPackageRecord,
        targetComponent: VirtualComponentRecord,
        allocation: SlotAllocation,
        onStageChanged: (LaunchStage) -> Unit,
    ): AppResult<StubLaunchPlan> {
        if (isHotRunningSlot(allocation) && processLauncher.moveSlotTaskToFront(allocation.slotIndex)) {
            logger.i(
                TAG,
                "Resumed existing guest task via moveToFront inside launch orchestrator",
                mapOf(
                    "packageName" to pkgRecord.packageName,
                    "slot" to allocation.slotIndex.toString(),
                ),
            )
            onStageChanged(LaunchStage.FIRST_FRAME_RENDERED)
            val rawIntent = processLauncher.createTargetActivityIntent(pkgRecord.packageName, targetComponent.className)
            return AppResult.Success(
                StubLaunchPlan(
                    packageRecord = pkgRecord,
                    targetComponent = targetComponent,
                    allocation = allocation,
                    stubIntent = rawIntent,
                ),
            )
        }
        onStageChanged(LaunchStage.STARTING_ACTIVITY)
        return dispatchStubActivity(pkgRecord, targetComponent, allocation)
    }

    private suspend fun dispatchStubActivity(
        pkgRecord: VirtualPackageRecord,
        targetComponent: VirtualComponentRecord,
        allocation: SlotAllocation,
    ): AppResult<StubLaunchPlan> {
        val rawIntent = processLauncher.createTargetActivityIntent(pkgRecord.packageName, targetComponent.className)
        val rewriteResult = intentRewriter.rewriteActivityIntent(
            targetIntent = rawIntent,
            slotIndex = allocation.slotIndex,
            targetPackageName = pkgRecord.packageName,
            targetClassName = targetComponent.className,
            userId = pkgRecord.userId,
            isTranslucent = targetComponent.isTranslucent,
            screenOrientation = targetComponent.screenOrientation,
        )
        if (rewriteResult is AppResult.Failure) {
            rollbackAllocation(allocation)
            return rewriteResult
        }
        val stubIntent = (rewriteResult as AppResult.Success).data
        val startResult = processLauncher.startStubActivity(
            stubIntent = stubIntent,
            slotIndex = allocation.slotIndex,
            clearExistingTask = !allocation.reused,
        )
        if (startResult is AppResult.Failure) {
            rollbackAllocation(allocation)
            return startResult
        }
        logger.i(
            TAG,
            "Launched guest activity in stub slot",
            mapOf(
                "packageName" to pkgRecord.packageName,
                "activity" to targetComponent.className,
                "slot" to allocation.slotIndex.toString(),
                "reused" to allocation.reused.toString(),
            ),
        )
        return AppResult.Success(
            StubLaunchPlan(
                packageRecord = pkgRecord,
                targetComponent = targetComponent,
                allocation = allocation,
                stubIntent = stubIntent,
            ),
        )
    }

    internal suspend fun terminateStaleCachedSlotIfNeeded(packageName: String, allocation: SlotAllocation) {
        if (!allocation.reused && processLauncher.isSlotProcessAlive(allocation.slotIndex, pid = null)) {
            logger.w(
                TAG,
                "Terminating stale cached Linux process before reusing freshly allocated slot",
                mapOf("packageName" to packageName, "slot" to allocation.slotIndex.toString()),
            )
            onBeforeTerminateSlot(allocation.slotIndex)
            processLauncher.terminateSlotProcess(allocation.slotIndex, pid = null)
            repeat(STALE_SLOT_EXIT_POLL_ATTEMPTS) {
                if (!processLauncher.isSlotProcessAlive(allocation.slotIndex, pid = null)) return
                delay(STALE_SLOT_EXIT_POLL_MS)
            }
        }
    }

    private fun registerPackageProviders(pkgRecord: VirtualPackageRecord, slotIndex: Int) {
        pkgRecord.components
            .filter { it.kind == VirtualComponentKind.PROVIDER }
            .flatMap { it.authorities }
            .forEach { authority ->
                intentRewriter.registerProviderAuthority(authority, slotIndex)
            }
    }

    private suspend fun cleanupDeadSlot(slotIndex: Int) {
        val pid = slotPool.getSlot(slotIndex)?.pid
        onBeforeTerminateSlot(slotIndex)
        intentRewriter.clearAuthoritiesForSlot(slotIndex)
        slotPool.releaseSlot(slotIndex)
        processLauncher.terminateSlotProcess(slotIndex, pid)
    }

    private suspend fun rollbackAllocation(allocation: SlotAllocation) {
        if (!allocation.reused) {
            intentRewriter.clearAuthoritiesForSlot(allocation.slotIndex)
            slotPool.releaseSlot(allocation.slotIndex)
        }
    }

    companion object {
        private const val TAG = "GuestLaunchOrchestrator"
        private const val MAX_DEAD_SLOT_RETRIES = 1
        private const val STALE_SLOT_EXIT_POLL_ATTEMPTS = 15
        private const val STALE_SLOT_EXIT_POLL_MS = 20L
    }
}
