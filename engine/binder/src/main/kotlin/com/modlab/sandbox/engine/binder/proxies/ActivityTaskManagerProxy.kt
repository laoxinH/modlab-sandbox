package com.modlab.sandbox.engine.binder.proxies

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
}

/**
 * System service proxy for `activity_task` (`IActivityTaskManager`) targeting Android 15-17+.
 */
class ActivityTaskManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val startIntentDelegate: ActivityStartIntentDelegate? = null,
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
            "getTaskForActivity",
            "getCallingPackage",
            "getCallingActivity",
            "getTasks",
            "getAppTasks",
            "moveTaskToFront",
            "setTaskDescription",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    private fun interceptStartActivity(invocation: InvocationContext): Any? {
        val delegate = startIntentDelegate
        if (delegate != null) {
            applyIntentDelegate(invocation.args, invocation.method.name, delegate)
        }
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return invocation.proceed()
    }

    private fun applyIntentDelegate(args: Array<Any?>, methodName: String, delegate: ActivityStartIntentDelegate) {
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Intent -> {
                    val rewritten = delegate.rewriteStartIntent(methodName, arg)
                    if (rewritten != null) args[index] = rewritten
                }

                is Array<*> -> rewriteIntentArray(arg, methodName, delegate)
            }
        }
    }

    private fun rewriteIntentArray(array: Array<*>, methodName: String, delegate: ActivityStartIntentDelegate) {
        if (!array.isArrayOf<Intent>()) return
        @Suppress("UNCHECKED_CAST")
        val intents = array as Array<Intent?>
        for (index in intents.indices) {
            val item = intents[index] ?: continue
            val rewritten = delegate.rewriteStartIntent(methodName, item)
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

    companion object {
        const val SERVICE_NAME = "activity_task"
        private const val STUB_CLASS = "android.app.IActivityTaskManager\$Stub"
        private const val ATM_CLASS = "android.app.ActivityTaskManager"
    }
}
