package com.modlab.sandbox.engine.binder.proxies

import android.app.job.JobInfo
import android.os.Bundle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.BinderContext
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JobSchedulerAndSettingsProxyTest {
    private interface FakeJobScheduler {
        fun cancel(jobId: Int)

        fun cancelInNamespace(namespace: String, jobId: Int)

        fun getPendingJob(jobId: Int): JobInfo?

        fun getAllPendingJobs(): List<JobInfo>
    }

    private interface FakeSettingsProvider {
        fun call(callingPkg: String, authority: String, method: String, arg: String?, extras: Bundle?): Bundle?
    }

    @Test
    fun jobSchedulerProxy_mapsJobIdAndFiltersPendingJobsByDelegate() {
        val guestJobA = mockk<JobInfo>(relaxed = true)
        val guestJobB = mockk<JobInfo>(relaxed = true)
        val unwrappedJobA = mockk<JobInfo>(relaxed = true)
        val recordedCancelledIds = mutableListOf<Int>()
        val recordedQueriedIds = mutableListOf<Int>()

        val target = object : FakeJobScheduler {
            override fun cancel(jobId: Int) {
                recordedCancelledIds += jobId
            }

            override fun cancelInNamespace(namespace: String, jobId: Int) {
                recordedCancelledIds += jobId
            }

            override fun getPendingJob(jobId: Int): JobInfo? {
                recordedQueriedIds += jobId
                return guestJobA
            }

            override fun getAllPendingJobs(): List<JobInfo> = listOf(guestJobA, guestJobB)
        }

        val delegate = object : JobInfoDelegate {
            override fun rewriteJobInfo(jobInfo: JobInfo): JobInfo = jobInfo

            override fun mapJobId(jobId: Int): Int = jobId xor 0x1234_0000

            override fun unwrapPendingJob(jobInfo: JobInfo): JobInfo? = if (jobInfo ===
                guestJobA
            ) {
                unwrappedJobA
            } else {
                null
            }
        }

        val proxy = JobSchedulerProxy(
            binderContext = BinderContext(hostPackageName = "com.modlab.sandbox", guestPackageName = "com.guest.app"),
            jobInfoDelegate = delegate,
        )
        val wrapped = (proxy.createProxyForTarget(target) as AppResult.Success).data as FakeJobScheduler

        wrapped.cancel(42)
        wrapped.cancelInNamespace("androidx.work.systemjobscheduler", 7)
        val pendingSingle = wrapped.getPendingJob(42)
        val pendingAll = wrapped.getAllPendingJobs()

        assertEquals(listOf(42 xor 0x1234_0000, 7 xor 0x1234_0000), recordedCancelledIds)
        assertEquals(listOf(42 xor 0x1234_0000), recordedQueriedIds)
        assertSame(unwrappedJobA, pendingSingle)
        assertEquals(1, pendingAll.size)
        assertSame(unwrappedJobA, pendingAll.first())
    }

    @Test
    fun contentProviderProxy_quietlyDegradesLegacyReadOnlySettingsSecurityException() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.guest.legacy",
            onDiagnostic = { diagnostics += it },
        )
        val proxy = ContentProviderProxy(binderContext = context)
        val provider = object : FakeSettingsProvider {
            override fun call(
                callingPkg: String,
                authority: String,
                method: String,
                arg: String?,
                extras: Bundle?,
            ): Bundle? {
                if (authority == "settings" && method == "GET_secure" && arg == "bluetooth_name") {
                    throw SecurityException(
                        "Settings key: <bluetooth_name> is only readable to apps with targetSdkVersion <= 31",
                    )
                }
                throw SecurityException("Denied custom provider call")
            }
        }

        val wrappedResult = proxy.wrap(provider)
        assertTrue(wrappedResult is AppResult.Success)
        val wrapped = (wrappedResult as AppResult.Success).data as FakeSettingsProvider

        val degradedSettings = wrapped.call("com.guest.legacy", "settings", "GET_secure", "bluetooth_name", null)
        assertNotNull(degradedSettings)
        assertTrue(diagnostics.isEmpty(), "Read-only legacy settings restriction should not spam diagnostics")

        val degradedOther = wrapped.call("com.guest.legacy", "com.other.auth", "custom_method", null, null)
        assertNull(degradedOther)
        assertEquals(1, diagnostics.size)
    }
}
