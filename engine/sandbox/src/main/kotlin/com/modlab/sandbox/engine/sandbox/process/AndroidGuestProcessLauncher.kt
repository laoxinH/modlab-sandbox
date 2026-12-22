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
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult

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
        // Explicitly stop StubService$PN before killing the Linux process so AMS removes the
        // ServiceRecord immediately and never schedules a sticky background restart.
        runCatching {
            val stopIntent = Intent().setComponent(
                ComponentName(context.packageName, StubComponentNames.stubServiceClassName(slotIndex)),
            )
            context.stopService(stopIntent)
        }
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

    override fun terminateIsolatedSlot(slotIndex: Int): AppResult<Unit> {
        runCatching {
            val stopIntent = Intent().setComponent(
                ComponentName(context.packageName, StubComponentNames.stubIsolatedServiceClassName(slotIndex)),
            )
            context.stopService(stopIntent)
        }
        return AppResult.Success(Unit)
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
