package com.modlab.sandbox.engine.binder.proxies

import android.app.job.JobInfo
import android.app.job.JobScheduler
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * Optional delegate mounted by `engine:sandbox` to rewrite guest [JobInfo] entries to host stub JobServices.
 */
fun interface JobInfoDelegate {
    fun rewriteJobInfo(jobInfo: JobInfo): JobInfo?
}

/**
 * System service proxy for `jobscheduler` (`android.app.job.IJobScheduler`) targeting Android 15-17+.
 */
class JobSchedulerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val jobInfoDelegate: JobInfoDelegate? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptors(
            "schedule",
            "scheduleAsPackage",
            "enqueue",
            "scheduleInNamespace",
            interceptor = MethodInterceptor { interceptSchedule(it) },
        )
        registerInterceptors(
            "cancel",
            "cancelAll",
            "cancelInNamespace",
            "getAllPendingJobs",
            "getPendingJob",
            "getPendingJobsInNamespace",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    private fun interceptSchedule(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        rewriteJobInfoArgs(invocation.args)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "JobScheduler rejected guest job schedule; returning RESULT_FAILURE",
                cause = ex,
            )
            failureResultFor(invocation)
        } catch (ex: IllegalArgumentException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "JobScheduler invalid guest JobService component; returning RESULT_FAILURE",
                cause = ex,
            )
            failureResultFor(invocation)
        }
    }

    private fun rewriteJobInfoArgs(args: Array<Any?>) {
        val delegate = jobInfoDelegate ?: return
        for (index in args.indices) {
            val jobInfo = args[index] as? JobInfo ?: continue
            val mapped = delegate.rewriteJobInfo(jobInfo)
            if (mapped != null) {
                args[index] = mapped
            }
        }
    }

    private fun failureResultFor(invocation: InvocationContext): Any? {
        val returnType = invocation.method.returnType
        return if (returnType == Int::class.javaPrimitiveType || returnType == Int::class.javaObjectType) {
            JobScheduler.RESULT_FAILURE
        } else {
            invocation.defaultReturnValue()
        }
    }

    companion object {
        const val SERVICE_NAME = "jobscheduler"
        private const val STUB_CLASS = "android.app.job.IJobScheduler\$Stub"
    }
}
