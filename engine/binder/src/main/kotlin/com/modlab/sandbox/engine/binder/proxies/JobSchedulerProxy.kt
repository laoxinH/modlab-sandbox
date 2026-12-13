package com.modlab.sandbox.engine.binder.proxies

import android.app.job.JobInfo
import android.app.job.JobScheduler
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * Optional delegate mounted by `engine:sandbox` to rewrite guest [JobInfo] entries to host stub JobServices
 * and isolate job IDs per `(packageName, userId)`.
 */
fun interface JobInfoDelegate {
    fun rewriteJobInfo(jobInfo: JobInfo): JobInfo?

    fun mapJobId(jobId: Int): Int = jobId

    fun unwrapPendingJob(jobInfo: JobInfo): JobInfo? = jobInfo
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
            "cancelInNamespace",
            "getPendingJob",
            "getPendingJobInNamespace",
            "getPendingJobReason",
            "getPendingJobReasonInNamespace",
            interceptor = MethodInterceptor { interceptJobIdCall(it) },
        )
        registerInterceptors(
            "cancelAll",
            "cancelAllInNamespace",
            "getAllPendingJobs",
            "getPendingJobsInNamespace",
            "getAllPendingJobsInNamespaces",
            interceptor = MethodInterceptor { interceptPendingJobsQuery(it) },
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

    private fun interceptJobIdCall(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        mapFirstJobIdArg(invocation)
        val result = invocation.proceed()
        val delegate = jobInfoDelegate ?: return result
        return if (result is JobInfo) delegate.unwrapPendingJob(result) else result
    }

    private fun interceptPendingJobsQuery(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        val result = invocation.proceed()
        val delegate = jobInfoDelegate ?: return result
        return filterAndUnwrapPendingJobs(result, delegate)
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

    private fun mapFirstJobIdArg(invocation: InvocationContext) {
        val delegate = jobInfoDelegate ?: return
        val paramTypes = invocation.method.parameterTypes
        for (index in invocation.args.indices) {
            val isIntParam = index < paramTypes.size &&
                (paramTypes[index] == Int::class.javaPrimitiveType || paramTypes[index] == Int::class.javaObjectType)
            val rawId = invocation.args[index] as? Int ?: continue
            if (isIntParam) {
                invocation.args[index] = delegate.mapJobId(rawId)
                return
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun filterAndUnwrapPendingJobs(result: Any?, delegate: JobInfoDelegate): Any? = when (result) {
        null -> null

        is JobInfo -> delegate.unwrapPendingJob(result)

        is List<*> -> result.mapNotNull { item ->
            if (item is JobInfo) delegate.unwrapPendingJob(item) else item
        }

        else -> {
            // Handle ParceledListSlice<JobInfo> on Android 15+ without hard-referencing hidden framework types.
            val listMethod = result.javaClass.methods.firstOrNull { it.name == "getList" && it.parameterCount == 0 }
            val rawList = runCatching { listMethod?.invoke(result) as? MutableList<Any?> }.getOrNull()
            if (rawList != null) {
                val mapped = rawList.mapNotNull { item ->
                    if (item is JobInfo) delegate.unwrapPendingJob(item) else item
                }
                rawList.clear()
                rawList.addAll(mapped)
            }
            result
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
