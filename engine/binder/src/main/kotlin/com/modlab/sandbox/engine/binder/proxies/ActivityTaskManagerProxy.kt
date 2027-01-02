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

    fun rewriteStartIntent(methodName: String, intent: Intent, hasResultTo: Boolean, resolvedType: String?): Intent? =
        rewriteStartIntent(methodName, intent, hasResultTo)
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
    private val legacyStorageBridge: LegacyStoragePermissionBridge? = null,
    private val grantFlagStripAdapter: UriPermissionGrantHelper.GrantFlagStripAdapter =
        UriPermissionGrantHelper.AndroidGrantFlagStripAdapter,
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
        legacyStorageBridge?.rewriteRequestPermissionsStartArgs(invocation.args)
        invocation.rewriteArgs(RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY)
        return try {
            invocation.proceed()
        } catch (ex: SecurityException) {
            retryWithoutUriGrantFlagsIfEligible(invocation, ex)
        }
    }

    private fun retryWithoutUriGrantFlagsIfEligible(invocation: InvocationContext, ex: SecurityException): Any? {
        val canRetry = UriPermissionGrantHelper.isLikelyUriGrantSecurityException(ex) &&
            UriPermissionGrantHelper.stripGrantFlagsInArgs(invocation.args, grantFlagStripAdapter)
        if (!canRetry) throw ex
        recordInvocationError(
            methodName = invocation.method.name,
            code = BinderErrorCodes.SECURITY_DEGRADED,
            message = "IActivityTaskManager.${invocation.method.name} stripped URI grant flags and retried",
            cause = ex,
        )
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
                    val resolvedType = args.getOrNull(index + 1) as? String
                    val rewritten = delegate.rewriteStartIntent(methodName, arg, hasResultTo, resolvedType)
                    if (rewritten != null) {
                        args[index] = rewritten
                        clearStaleResolvedType(args, index, rewritten)
                    }
                }

                is Array<*> -> rewriteIntentArray(
                    array = arg,
                    resolvedTypes = args.getOrNull(index + 1) as? Array<*>,
                    methodName = methodName,
                    delegate = delegate,
                    hasResultTo = hasResultTo,
                )
            }
        }
    }

    private fun rewriteIntentArray(
        array: Array<*>,
        resolvedTypes: Array<*>?,
        methodName: String,
        delegate: ActivityStartIntentDelegate,
        hasResultTo: Boolean,
    ) {
        if (!array.isArrayOf<Intent>()) return
        @Suppress("UNCHECKED_CAST")
        val intents = array as Array<Intent?>

        @Suppress("UNCHECKED_CAST")
        val types = resolvedTypes?.takeIf { it.isArrayOf<String>() } as? Array<String?>
        for (index in intents.indices) {
            val item = intents[index]
            val resolvedType = types?.getOrNull(index)
            val rewritten = item?.let { delegate.rewriteStartIntent(methodName, it, hasResultTo, resolvedType) }
            if (rewritten != null) {
                intents[index] = rewritten
                if (types != null && shouldClearStaleResolvedType(rewritten, resolvedType)) {
                    types[index] = null
                }
            }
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
        val nextIndex = intentIndex + 1
        val nextArg = args.getOrNull(nextIndex) as? String ?: return
        if (shouldClearStaleResolvedType(rewritten, nextArg)) {
            args[nextIndex] = null
        }
    }

    private fun shouldClearStaleResolvedType(rewritten: Intent, resolvedType: String?): Boolean {
        val isExplicitStub = rewritten.component != null && rewritten.data == null && rewritten.type == null
        return isExplicitStub && resolvedType?.contains('/') == true
    }

    companion object {
        const val SERVICE_NAME = "activity_task"
        private const val STUB_CLASS = "android.app.IActivityTaskManager\$Stub"
        private const val ATM_CLASS = "android.app.ActivityTaskManager"
    }
}
