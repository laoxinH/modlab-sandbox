package com.modlab.sandbox.engine.binder.proxies

import android.app.ActivityManager
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.RewriteOptions
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * Optional delegate plugged by `engine:sandbox` to rewrite activity launch intents to stub activities.
 */
fun interface ActivityStartIntentDelegate {
    fun rewriteStartIntent(methodName: String, intent: Intent): Intent?

    fun rewriteStartIntent(methodName: String, intent: Intent, hasResultTo: Boolean): Intent? =
        rewriteStartIntent(methodName, intent)
}

/**
 * Optional delegate plugged by `engine:sandbox` to preserve sandbox-assigned Recents card labels
 * and badged icons whenever a guest calls `setTaskDescription`.
 */
fun interface TaskDescriptionProtector {
    fun protect(incoming: ActivityManager.TaskDescription): ActivityManager.TaskDescription?
}

/**
 * System service proxy for `activity_task` (`IActivityTaskManager`) targeting Android 15-17+.
 */
class ActivityTaskManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val startIntentDelegate: ActivityStartIntentDelegate? = null,
    private val taskDescriptionProtector: TaskDescriptionProtector? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptors(
            "startActivity",
            "startActivityAsUser",
            "startActivityWithFeature",
            "startActivities",
            "startActivityIntentSender",
            "startActivityAndWait",
            interceptor = MethodInterceptor { interceptStartActivity(it) },
        )
        registerInterceptors(
            "registerScreenCaptureObserver",
            "unregisterScreenCaptureObserver",
            interceptor = MethodInterceptor { interceptScreenCaptureObserver(it) },
        )
        registerInterceptor("setTaskDescription", MethodInterceptor { interceptSetTaskDescription(it) })
        registerInterceptors(
            "getTaskForActivity",
            "getCallingPackage",
            "getCallingActivity",
            "getTasks",
            "getAppTasks",
            "moveTaskToFront",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    private fun interceptScreenCaptureObserver(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            recordInvocationError(
                methodName = invocation.method.name,
                code = BinderErrorCodes.SECURITY_DEGRADED,
                message = "IActivityTaskManager.${invocation.method.name} SecurityException degraded safely",
                cause = ex,
            )
            invocation.defaultReturnValue()
        }
    }

    private fun interceptSetTaskDescription(invocation: InvocationContext): Any? {
        val protector = taskDescriptionProtector
        if (protector != null) {
            for (index in invocation.args.indices) {
                val td = invocation.args[index] as? ActivityManager.TaskDescription ?: continue
                val protectedTd = protector.protect(td)
                if (protectedTd != null) {
                    invocation.args[index] = protectedTd
                }
            }
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptStartActivity(invocation: InvocationContext): Any? {
        val delegate = startIntentDelegate
        if (delegate != null) {
            val hasResultTo = invocation.args.any { it is IBinder }
            applyIntentDelegate(invocation.args, invocation.method.name, delegate, hasResultTo)
        }
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return invocation.proceed()
    }

    private fun applyIntentDelegate(
        args: Array<Any?>,
        methodName: String,
        delegate: ActivityStartIntentDelegate,
        hasResultTo: Boolean,
    ) {
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Intent -> {
                    val rewritten = delegate.rewriteStartIntent(methodName, arg, hasResultTo)
                    if (rewritten != null) {
                        args[index] = rewritten
                        clearStaleResolvedType(args, index, rewritten)
                    }
                }

                is Array<*> -> rewriteIntentArray(arg, methodName, delegate, hasResultTo)
            }
        }
    }

    private fun rewriteIntentArray(
        array: Array<*>,
        methodName: String,
        delegate: ActivityStartIntentDelegate,
        hasResultTo: Boolean,
    ) {
        if (!array.isArrayOf<Intent>()) return
        @Suppress("UNCHECKED_CAST")
        val intents = array as Array<Intent?>
        for (index in intents.indices) {
            val item = intents[index] ?: continue
            val rewritten = delegate.rewriteStartIntent(methodName, item, hasResultTo)
            if (rewritten != null) intents[index] = rewritten
        }
    }

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        val atmClassResult = BinderReflection.findClass(ATM_CLASS, SERVICE_NAME)
        if (atmClassResult is AppResult.Failure) return null
        val atmClass = (atmClassResult as AppResult.Success).data
        val singletonResult = BinderReflection.getFieldValue(
            target = null,
            clazz = atmClass,
            fieldName = "IActivityTaskManagerSingleton",
            serviceName = SERVICE_NAME,
        )
        val singleton = (singletonResult as? AppResult.Success)?.data ?: return null
        val updateResult = BinderReflection.setFieldValue(
            target = singleton,
            clazz = singleton.javaClass,
            fieldName = "mInstance",
            value = proxyInterface,
            serviceName = SERVICE_NAME,
        )
        return (updateResult as? AppResult.Failure)?.let { failure ->
            binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "onPostInstall",
                code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                message = "ServiceManager hooked, but IActivityTaskManagerSingleton.mInstance update failed",
                cause = failure.error.cause,
            )
        }
    }

    private fun clearStaleResolvedType(args: Array<Any?>, intentIndex: Int, rewritten: Intent) {
        if (rewritten.component == null || rewritten.data != null || rewritten.type != null) return
        val nextIndex = intentIndex + 1
        val nextArg = args.getOrNull(nextIndex) as? String ?: return
        if (nextArg.contains('/')) {
            args[nextIndex] = null
        }
    }

    companion object {
        const val SERVICE_NAME = "activity_task"
        private const val STUB_CLASS = "android.app.IActivityTaskManager\$Stub"
        private const val ATM_CLASS = "android.app.ActivityTaskManager"
    }
}
