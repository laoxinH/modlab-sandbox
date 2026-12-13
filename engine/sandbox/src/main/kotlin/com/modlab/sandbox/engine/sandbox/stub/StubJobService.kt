package com.modlab.sandbox.engine.sandbox.stub

import android.app.job.JobParameters
import android.app.job.JobService

/**
 * Pre-declared `BIND_JOB_SERVICE` stub slots (`P0`..`P15`) hosting virtualized guest [JobService]
 * workloads (such as `androidx.work.impl.background.systemjob.SystemJobService`).
 */
open class StubJobService : JobService() {
    open val slotIndex: Int = StubActivity.UNASSIGNED_SLOT

    override fun onCreate() {
        super.onCreate()
        StubRuntimeHooks.lifecycleHook?.onStubComponentCreated(KIND_JOB_SERVICE, slotIndex, this)
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        val dispatcher = StubRuntimeHooks.jobDispatcher
        if (dispatcher == null) {
            if (params != null) {
                runCatching { jobFinished(params, false) }
            }
            return false
        }
        val started = dispatcher.onStartJob(slotIndex, this, params)
        if (!started && params != null) {
            runCatching { jobFinished(params, false) }
        }
        return started
    }

    override fun onStopJob(params: JobParameters?): Boolean =
        StubRuntimeHooks.jobDispatcher?.onStopJob(slotIndex, this, params) ?: false

    class P0 : StubJobService() {
        override val slotIndex: Int = 0
    }

    class P1 : StubJobService() {
        override val slotIndex: Int = 1
    }

    class P2 : StubJobService() {
        override val slotIndex: Int = 2
    }

    class P3 : StubJobService() {
        override val slotIndex: Int = 3
    }

    class P4 : StubJobService() {
        override val slotIndex: Int = 4
    }

    class P5 : StubJobService() {
        override val slotIndex: Int = 5
    }

    class P6 : StubJobService() {
        override val slotIndex: Int = 6
    }

    class P7 : StubJobService() {
        override val slotIndex: Int = 7
    }

    class P8 : StubJobService() {
        override val slotIndex: Int = 8
    }

    class P9 : StubJobService() {
        override val slotIndex: Int = 9
    }

    class P10 : StubJobService() {
        override val slotIndex: Int = 10
    }

    class P11 : StubJobService() {
        override val slotIndex: Int = 11
    }

    class P12 : StubJobService() {
        override val slotIndex: Int = 12
    }

    class P13 : StubJobService() {
        override val slotIndex: Int = 13
    }

    class P14 : StubJobService() {
        override val slotIndex: Int = 14
    }

    class P15 : StubJobService() {
        override val slotIndex: Int = 15
    }

    companion object {
        const val KIND_JOB_SERVICE = "job_service"
    }
}
