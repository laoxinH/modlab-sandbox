package com.modlab.sandbox.engine.sandbox.process

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.VirtualApp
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

    fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit>
}

class AndroidGuestProcessLauncher(private val context: Context) : GuestProcessLauncher {
    override fun createTargetActivityIntent(packageName: String, className: String): Intent =
        Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(packageName, className)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> = runCatchingResult(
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
        stubIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(stubIntent)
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
        if (pid != null && pid > 0) {
            android.os.Process.killProcess(pid)
            return@runCatchingResult
        }
        val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatchingResult
        val expectedProcess = StubComponentNames.fullProcessName(context.packageName, slotIndex)
        am.runningAppProcesses
            ?.filter { it.processName == expectedProcess }
            ?.forEach { proc -> android.os.Process.killProcess(proc.pid) }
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
) {
    fun observeSlots(): StateFlow<List<ProcessSlotSnapshot>> = slotPool.observeSlots()

    fun activeSlotCount(): Int = slotPool.activeSlotCount()

    fun isPackageRunning(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Boolean =
        slotPool.findSlot(packageName, userId) != null

    suspend fun prepareAndLaunchActivity(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        activityClassName: String? = null,
        beforeStartStub: (suspend (Int) -> Unit)? = null,
    ): AppResult<StubLaunchPlan> = when (val pkgResult = packageStore.requirePackage(packageName, userId)) {
        is AppResult.Failure -> pkgResult
        is AppResult.Success -> launchResolvedPackage(pkgResult.data, activityClassName, userId, beforeStartStub)
    }

    private suspend fun launchResolvedPackage(
        pkgRecord: VirtualPackageRecord,
        activityClassName: String?,
        userId: Int,
        beforeStartStub: (suspend (Int) -> Unit)?,
    ): AppResult<StubLaunchPlan> =
        when (val targetResult = resolveTargetActivity(pkgRecord, activityClassName, userId)) {
            is AppResult.Failure -> targetResult

            is AppResult.Success -> when (val slotResult = slotPool.acquireSlot(pkgRecord.packageName, userId)) {
                is AppResult.Failure -> slotResult
                is AppResult.Success -> finalizeLaunch(pkgRecord, targetResult.data, slotResult.data, beforeStartStub)
            }
        }

    suspend fun stopPackage(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Unit> {
        val releasedResult = slotPool.releaseByPackage(packageName, userId)
        if (releasedResult is AppResult.Failure) return releasedResult
        val previous = (releasedResult as AppResult.Success).data ?: return AppResult.Success(Unit)

        intentRewriter.clearAuthoritiesForSlot(previous.slotIndex)
        logger.i(
            TAG,
            "Stopping guest package process slot",
            mapOf("packageName" to packageName, "slot" to previous.slotIndex.toString()),
        )
        return processLauncher.terminateSlotProcess(previous.slotIndex, previous.pid)
    }

    suspend fun markSlotProcessRunning(slotIndex: Int, pid: Int): AppResult<ProcessSlotSnapshot> =
        slotPool.markRunning(slotIndex, pid)

    private suspend fun finalizeLaunch(
        pkgRecord: VirtualPackageRecord,
        targetComponent: VirtualComponentRecord,
        allocation: SlotAllocation,
        beforeStartStub: (suspend (Int) -> Unit)? = null,
    ): AppResult<StubLaunchPlan> {
        registerPackageProviders(pkgRecord, allocation.slotIndex)
        beforeStartStub?.invoke(allocation.slotIndex)
        val rawIntent = processLauncher.createTargetActivityIntent(pkgRecord.packageName, targetComponent.className)
        val rewriteResult = intentRewriter.rewriteActivityIntent(
            targetIntent = rawIntent,
            slotIndex = allocation.slotIndex,
            targetPackageName = pkgRecord.packageName,
            targetClassName = targetComponent.className,
            userId = pkgRecord.userId,
            isTranslucent = targetComponent.isTranslucent,
        )
        if (rewriteResult is AppResult.Failure) {
            rollbackAllocation(allocation)
            return rewriteResult
        }
        val stubIntent = (rewriteResult as AppResult.Success).data
        val startResult = processLauncher.startStubActivity(stubIntent, allocation.slotIndex)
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

    private fun registerPackageProviders(pkgRecord: VirtualPackageRecord, slotIndex: Int) {
        pkgRecord.components
            .filter { it.kind == VirtualComponentKind.PROVIDER }
            .flatMap { it.authorities }
            .forEach { authority ->
                intentRewriter.registerProviderAuthority(authority, slotIndex)
            }
    }

    private suspend fun rollbackAllocation(allocation: SlotAllocation) {
        if (!allocation.reused) {
            intentRewriter.clearAuthoritiesForSlot(allocation.slotIndex)
            slotPool.releaseSlot(allocation.slotIndex)
        }
    }

    companion object {
        private const val TAG = "CoreCoordinator"
        const val CODE_ACTIVITY_NOT_FOUND = "ENG_PKG_ACTIVITY_NOT_FOUND"
    }
}
