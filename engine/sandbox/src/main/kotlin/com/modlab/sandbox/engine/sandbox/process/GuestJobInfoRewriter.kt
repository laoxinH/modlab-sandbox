package com.modlab.sandbox.engine.sandbox.process

import android.app.job.JobInfo
import android.content.ComponentName
import android.os.Parcel
import android.os.PersistableBundle
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.proxies.JobInfoDelegate

/**
 * Rewrites guest [JobInfo] entries to target host `StubJobService$P<slot>`, namespaces job IDs
 * per `(guestPackageName, userId)` via a deterministic 31-bit bijection, and strips `isPersisted`
 * so `JobSchedulerService` schedules WorkManager/JobScheduler jobs cleanly without host boot permission.
 */
class GuestJobInfoRewriter(
    private val hostPackageName: String,
    private val guestPackageName: String,
    private val userId: Int,
    private val slotIndex: Int,
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
) : JobInfoDelegate {
    private val stubComponent: ComponentName = ComponentName(
        hostPackageName,
        StubComponentNames.stubJobServiceClassName(slotIndex),
    )

    override fun mapJobId(jobId: Int): Int = namespaceJobId(guestPackageName, userId, jobId)

    override fun rewriteJobInfo(jobInfo: JobInfo): JobInfo? {
        val originalService = jobInfo.service
        if (originalService.packageName == hostPackageName &&
            StubComponentNames.parseSlotIndexFromClassName(originalService.className) != null
        ) {
            return jobInfo
        }
        val cloned = cloneJobInfo(jobInfo) ?: return null
        val rewrittenExtras = PersistableBundle(cloned.extras).apply {
            putString(EXTRA_TARGET_PACKAGE, originalService.packageName)
            putString(EXTRA_TARGET_CLASS, originalService.className)
            putInt(EXTRA_TARGET_USER_ID, userId)
            putInt(EXTRA_ORIGINAL_JOB_ID, cloned.id)
        }
        val serviceOk = setField(cloned, "service", stubComponent)
        val idOk = setField(cloned, "jobId", mapJobId(cloned.id))
        val extrasOk = setField(cloned, "extras", rewrittenExtras)
        setField(cloned, "isPersisted", false)
        return if (serviceOk && idOk && extrasOk) cloned else null
    }

    override fun unwrapPendingJob(jobInfo: JobInfo): JobInfo? {
        val extras = jobInfo.extras
        val targetPkg = extras.getString(EXTRA_TARGET_PACKAGE) ?: return jobInfo
        val targetUserId = extras.getInt(EXTRA_TARGET_USER_ID, userId)
        val targetClass = extras.getString(EXTRA_TARGET_CLASS)
        val matchesGuest = targetPkg == guestPackageName && targetUserId == userId && !targetClass.isNullOrBlank()
        val cloned = if (matchesGuest) cloneJobInfo(jobInfo) else null
        return if (cloned != null && targetClass != null) {
            restoreOriginalJobFields(cloned, targetPkg, targetClass, extras)
        } else {
            null
        }
    }

    private fun restoreOriginalJobFields(
        cloned: JobInfo,
        targetPkg: String,
        targetClass: String,
        extras: PersistableBundle,
    ): JobInfo {
        val originalJobId = extras.getInt(EXTRA_ORIGINAL_JOB_ID, unmapJobId(guestPackageName, userId, cloned.id))
        val cleanedExtras = PersistableBundle(cloned.extras).apply {
            remove(EXTRA_TARGET_PACKAGE)
            remove(EXTRA_TARGET_CLASS)
            remove(EXTRA_TARGET_USER_ID)
            remove(EXTRA_ORIGINAL_JOB_ID)
        }
        setField(cloned, "service", ComponentName(targetPkg, targetClass))
        setField(cloned, "jobId", originalJobId)
        setField(cloned, "extras", cleanedExtras)
        return cloned
    }

    private fun cloneJobInfo(source: JobInfo): JobInfo? {
        val parcel = Parcel.obtain()
        return try {
            source.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            JobInfo.CREATOR.createFromParcel(parcel)
        } catch (_: RuntimeException) {
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun setField(target: JobInfo, fieldName: String, value: Any?): Boolean {
        val field = (reflector.findField(JobInfo::class.java, fieldName) as? AppResult.Success)?.data
            ?: return false
        return reflector.setFieldValue(field, target, value) is AppResult.Success
    }

    companion object {
        const val EXTRA_TARGET_PACKAGE = "__modlab_job_pkg"
        const val EXTRA_TARGET_CLASS = "__modlab_job_cls"
        const val EXTRA_TARGET_USER_ID = "__modlab_job_uid"
        const val EXTRA_ORIGINAL_JOB_ID = "__modlab_job_orig_id"

        /**
         * Deterministic, self-inverse 31-bit job-ID namespace bijection per `(packageName, userId)`.
         *
         * Keeps mapped IDs non-negative (`>= 0`) and isolates different guest apps sharing the same host UID.
         */
        fun namespaceJobId(packageName: String, userId: Int, originalJobId: Int): Int {
            val mask = computeNamespaceMask(packageName, userId)
            return (originalJobId xor mask) and NON_NEGATIVE_MASK
        }

        fun unmapJobId(packageName: String, userId: Int, namespacedJobId: Int): Int {
            val mask = computeNamespaceMask(packageName, userId)
            return (namespacedJobId xor mask) and NON_NEGATIVE_MASK
        }

        private fun computeNamespaceMask(packageName: String, userId: Int): Int {
            val rawHash = "$userId:$packageName".hashCode()
            val shifted = (rawHash shl NAMESPACE_SHIFT) and NAMESPACE_BITS_MASK
            return if (shifted == 0) FALLBACK_NAMESPACE_BITS else shifted
        }

        private const val NON_NEGATIVE_MASK = 0x7FFF_FFFF
        private const val NAMESPACE_SHIFT = 16
        private const val NAMESPACE_BITS_MASK = 0x7FFF_0000
        private const val FALLBACK_NAMESPACE_BITS = 0x3A5C_0000
    }
}
