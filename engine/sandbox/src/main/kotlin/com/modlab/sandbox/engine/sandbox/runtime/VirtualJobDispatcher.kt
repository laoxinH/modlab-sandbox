package com.modlab.sandbox.engine.sandbox.runtime

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Intent
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapReport
import com.modlab.sandbox.engine.sandbox.process.GuestJobInfoRewriter
import com.modlab.sandbox.engine.sandbox.stub.StubJobDispatcher
import java.util.concurrent.ConcurrentHashMap

/**
 * Dispatches `StubJobService$P0..P15` callbacks to instantiated guest [JobService] instances
 * inside an already-bootstrapped guest slot.
 */
class VirtualJobDispatcher(
    private val report: GuestBootstrapReport,
    private val serviceFactory: GuestServiceFactory = AndroidGuestServiceFactory(),
    private val logger: ModLabLogger = NoOpModLabLogger,
) : StubJobDispatcher {
    private val activeJobServices = ConcurrentHashMap<String, JobService>()

    override fun onStartJob(slotIndex: Int, hostJobService: JobService, params: JobParameters?): Boolean {
        val target = resolveTarget(params) ?: return false
        val guestService = getOrCreateGuestJobService(hostJobService, target.className) ?: return false
        return runCatching { guestService.onStartJob(params) }
            .onFailure { ex ->
                logger.w(
                    TAG,
                    "Guest JobService.onStartJob failed",
                    mapOf("packageName" to target.packageName, "className" to target.className),
                    ex,
                )
            }
            .getOrDefault(false)
    }

    override fun onStopJob(slotIndex: Int, hostJobService: JobService, params: JobParameters?): Boolean {
        val target = resolveTarget(params) ?: return false
        val guestService = activeJobServices[target.className] ?: return false
        return runCatching { guestService.onStopJob(params) }
            .onFailure { ex ->
                logger.w(
                    TAG,
                    "Guest JobService.onStopJob failed",
                    mapOf("packageName" to target.packageName, "className" to target.className),
                    ex,
                )
            }
            .getOrDefault(false)
    }

    private fun resolveTarget(params: JobParameters?): JobTarget? {
        val extras = params?.extras ?: return null
        val pkg = extras.getString(GuestJobInfoRewriter.EXTRA_TARGET_PACKAGE)?.trim().orEmpty()
        val cls = extras.getString(GuestJobInfoRewriter.EXTRA_TARGET_CLASS)?.trim().orEmpty()
        val targetUserId = extras.getInt(GuestJobInfoRewriter.EXTRA_TARGET_USER_ID, report.userId)
        val matches = pkg.isNotEmpty() && cls.isNotEmpty() && pkg == report.packageName && targetUserId == report.userId
        return if (matches) JobTarget(pkg, cls) else null
    }

    private fun getOrCreateGuestJobService(hostJobService: JobService, className: String): JobService? {
        activeJobServices[className]?.let { return it }
        val intent = Intent().setClassName(report.packageName, className)
        val created = when (val result = serviceFactory.createAndAttach(hostJobService, report, className, intent)) {
            is AppResult.Success -> result.data as? JobService

            is AppResult.Failure -> {
                logger.w(
                    TAG,
                    "Failed to create guest JobService",
                    mapOf("packageName" to report.packageName, "className" to className, "code" to result.error.code),
                    result.error.cause,
                )
                null
            }
        } ?: return null

        return runCatching {
            created.onCreate()
            // Initialize JobService's internal JobServiceEngine so guest jobFinished() works natively.
            created.onBind(intent)
            activeJobServices.putIfAbsent(className, created) ?: created
        }.onFailure { ex ->
            logger.w(
                TAG,
                "Guest JobService.onCreate/onBind failed",
                mapOf("packageName" to report.packageName, "className" to className),
                ex,
            )
        }.getOrNull()
    }

    private data class JobTarget(val packageName: String, val className: String)

    companion object {
        private const val TAG = "VirtualJobDispatcher"
    }
}
