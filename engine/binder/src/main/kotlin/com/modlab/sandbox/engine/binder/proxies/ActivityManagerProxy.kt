package com.modlab.sandbox.engine.binder.proxies

import android.app.ActivityManager
import android.content.Intent
import android.os.IBinder
import android.os.Process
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
 * Optional hook delegate for `engine:sandbox` to rewrite component intents before AMS dispatch.
 */
fun interface ActivityServiceIntentDelegate {
    fun rewriteIntent(methodName: String, intent: Intent): Intent?
}

/**
 * System service proxy for `activity` (`IActivityManager`) targeting Android 15-17+.
 */
class ActivityManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val contentProviderProxy: ContentProviderProxy? = null,
    private val intentDelegate: ActivityServiceIntentDelegate? = null,
    private val contentProviderResolutionDelegate: ContentProviderResolutionDelegate? = null,
    coldStartConfig: ContentProviderColdStartConfig = ContentProviderColdStartConfig(),
    private val myPidProvider: () -> Int = { Process.myPid() },
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    private val coldStartHelper = ContentProviderColdStartHelper(
        serviceName = SERVICE_NAME,
        config = coldStartConfig,
    )

    init {
        registerInterceptors(
            "startService",
            "stopService",
            "bindService",
            "bindServiceInstance",
            "bindIsolatedService",
            "broadcastIntent",
            "broadcastIntentWithFeature",
            "broadcastIntentLocked",
            "getIntentSender",
            "getIntentSenderWithFeature",
            interceptor = MethodInterceptor { interceptIntentDispatch(it) },
        )
        registerInterceptors(
            "registerReceiver",
            "registerReceiverWithFeature",
            interceptor = MethodInterceptor { interceptRegisterReceiver(it) },
        )
        registerInterceptors(
            "unbindService",
            "publishService",
            "serviceDoneExecuting",
            "setServiceForeground",
            "checkPermission",
            "checkUriPermission",
            "getServices",
            interceptor = RewriteArgsInterceptor(),
        )
        registerInterceptor(
            "getRunningAppProcesses",
            interceptor = MethodInterceptor { interceptGetRunningAppProcesses(it) },
        )
        registerInterceptors(
            "getContentProvider",
            "getContentProviderExternal",
            interceptor = MethodInterceptor { interceptContentProviderAcquisition(it) },
        )
    }

    private fun interceptRegisterReceiver(invocation: InvocationContext): Any? {
        BroadcastPermissionSanitizer.stripCustomRegisterReceiverPermission(invocation.args)
        BroadcastPermissionSanitizer.ensureReceiverExportFlag(invocation.args)
        VirtualBroadcastReceiverSupport.wrapRegisteredReceiver(invocation.args)
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptGetRunningAppProcesses(invocation: InvocationContext): Any? {
        invocation.rewriteArgs()
        val result = invocation.proceed()
        val processes = result as? List<*> ?: return result
        val currentPid = myPidProvider()
        val hostPkg = binderContext.hostPackageName
        val targetProcessName = binderContext.guestProcessName.ifBlank { binderContext.guestPackageName }
        val filtered = ArrayList<Any?>(processes.size)
        for (entry in processes) {
            val info = entry as? ActivityManager.RunningAppProcessInfo
            if (info == null) {
                filtered.add(entry)
                continue
            }
            if (info.pid == currentPid) {
                info.processName = targetProcessName
                info.pkgList = arrayOf(binderContext.guestPackageName)
                filtered.add(info)
            } else if (hostPkg.isBlank() || info.processName != hostPkg) {
                // Never expose the host main process to guests: apps that clean up their process
                // group via getRunningAppProcesses() + Process.killProcess() would otherwise
                // SIGKILL the sandbox host process itself when exiting.
                filtered.add(info)
            }
        }
        return filtered
    }

    private fun interceptIntentDispatch(invocation: InvocationContext): Any? {
        if (invocation.method.name.startsWith("broadcastIntent")) {
            BroadcastPermissionSanitizer.stripCustomBroadcastPermissions(invocation.args)
        }
        val delegate = intentDelegate
        val effectiveMethodName = resolveIntentDispatchMethodName(invocation.method.name, invocation.args)
        val requiresForeground = resolveRequiresForeground(invocation)
        val anyIntentRewrittenByDelegate = delegate != null &&
            applyIntentDelegate(invocation.args, effectiveMethodName, delegate, requiresForeground)
        if (anyIntentRewrittenByDelegate) {
            IsolatedServiceBindingSanitizer.clearInstanceNameForVirtualStub(invocation.method, invocation.args)
            if (requiresForeground && hasIsolatedStubIntent(invocation.args)) {
                clearRequiresForeground(invocation)
            }
        } else if (invocation.method.name.startsWith("bind")) {
            ExternalServiceConnectionSupport.wrapExternalServiceConnection(
                args = invocation.args,
                hostPackageName = binderContext.hostPackageName,
                guestPackageName = binderContext.guestPackageName,
                onDiagnostic = binderContext.onDiagnostic,
            )
        }
        val preserveUnmappedIntent = anyIntentRewrittenByDelegate ||
            invocation.method.name.contains("Service") ||
            invocation.method.name.startsWith("getIntentSender")
        val options = if (preserveUnmappedIntent) {
            RewriteOptions.PACKAGE_AND_ATTRIBUTION_ONLY
        } else {
            RewriteOptions.DEFAULT
        }
        invocation.rewriteArgs(options)
        if (invocation.method.name == "startService") {
            return proceedStartServiceSafely(invocation)
        }
        return invocation.proceed()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun proceedStartServiceSafely(invocation: InvocationContext): Any? = try {
        invocation.proceed()
    } catch (ex: Throwable) {
        val bgBlocked = IsolatedServiceBindingSanitizer.unwrapBackgroundStartException(ex) ?: throw ex
        recordInvocationError(
            methodName = invocation.method.name,
            code = BinderErrorCodes.BACKGROUND_SERVICE_BLOCKED,
            message = "Degraded background startService restriction: ${bgBlocked.message}",
            cause = bgBlocked,
        )
        null
    }

    private fun applyIntentDelegate(
        args: Array<Any?>,
        methodName: String,
        delegate: ActivityServiceIntentDelegate,
        requiresForeground: Boolean,
    ): Boolean {
        var rewrittenAny = false
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Intent -> {
                    val mapped = delegate.rewriteIntent(methodName, arg)
                    if (mapped != null) {
                        markForegroundRequirement(mapped, requiresForeground)
                        args[index] = mapped
                        rewrittenAny = true
                    }
                }

                is Array<*> -> if (rewriteIntentArray(arg, methodName, delegate, requiresForeground)) {
                    rewrittenAny = true
                }
            }
        }
        return rewrittenAny
    }

    private fun rewriteIntentArray(
        array: Array<*>,
        methodName: String,
        delegate: ActivityServiceIntentDelegate,
        requiresForeground: Boolean,
    ): Boolean {
        if (!array.isArrayOf<Intent>()) return false
        @Suppress("UNCHECKED_CAST")
        val intents = array as Array<Intent?>
        var rewrittenAny = false
        for (index in intents.indices) {
            val item = intents[index] ?: continue
            val mapped = delegate.rewriteIntent(methodName, item)
            if (mapped != null) {
                markForegroundRequirement(mapped, requiresForeground)
                intents[index] = mapped
                rewrittenAny = true
            }
        }
        return rewrittenAny
    }

    private fun markForegroundRequirement(intent: Intent, requiresForeground: Boolean) {
        if (requiresForeground &&
            !isIsolatedStubIntent(intent) &&
            intent.component?.packageName == binderContext.hostPackageName
        ) {
            intent.putExtra(EXTRA_SERVICE_REQUIRE_FOREGROUND, true)
        }
    }

    private fun isIsolatedStubIntent(intent: Intent): Boolean =
        intent.component?.className?.contains(ISOLATED_STUB_CLASS_MARKER) == true

    private fun hasIsolatedStubIntent(args: Array<Any?>): Boolean = args.any { arg ->
        arg is Intent && isIsolatedStubIntent(arg)
    }

    /**
     * `IActivityManager.startService()` carries a `requireForeground` boolean for
     * `Context.startForegroundService()`. Normal stub services (`StubService$PN`) satisfy the
     * 5-second `startForeground()` contract via `StubServiceForegroundNotifier`, whereas genuine
     * `android:isolatedProcess="true"` stubs (`StubIsolatedService$I<k>`) cannot promote to
     * foreground services in Android and must downgrade `requireForeground` to `false`.
     */
    private fun resolveRequiresForeground(invocation: InvocationContext): Boolean {
        val booleanIndex = findStartServiceRequireForegroundIndex(invocation)
        return booleanIndex >= 0 && invocation.args.getOrNull(booleanIndex) == true
    }

    private fun clearRequiresForeground(invocation: InvocationContext) {
        val booleanIndex = findStartServiceRequireForegroundIndex(invocation)
        if (booleanIndex >= 0) {
            invocation.args[booleanIndex] = false
        }
    }

    private fun findStartServiceRequireForegroundIndex(invocation: InvocationContext): Int {
        if (invocation.method.name != "startService") return -1
        return invocation.method.parameterTypes.indexOfFirst { type ->
            type == Boolean::class.javaPrimitiveType || type == Boolean::class.javaObjectType
        }
    }

    private fun resolveIntentDispatchMethodName(methodName: String, args: Array<Any?>): String {
        if (!methodName.startsWith("getIntentSender")) return methodName
        return when (args.firstOrNull { it is Int } as? Int) {
            INTENT_SENDER_BROADCAST -> METHOD_INTENT_SENDER_BROADCAST
            INTENT_SENDER_ACTIVITY -> METHOD_INTENT_SENDER_ACTIVITY
            INTENT_SENDER_SERVICE, INTENT_SENDER_FOREGROUND_SERVICE -> METHOD_INTENT_SENDER_SERVICE
            else -> methodName
        }
    }

    private fun interceptContentProviderAcquisition(invocation: InvocationContext): Any? {
        val resolved = resolveAndRewriteProviderAuthority(invocation)
        invocation.rewriteArgs()
        if (resolved != null && isLocalSlotStubAuthority(resolved.stubAuthority)) {
            // The stub provider for this slot lives in the same process. Presenting the host
            // identity lets AMS return a local holder immediately instead of cold-start polling
            // (which costs 5s per query for apps that read their own providers during attach).
            forceHostPackageArgs(invocation)
            return invocation.proceed()
        }
        val initialHolder = invocation.proceed() ?: return null
        val holder = if (resolved != null) {
            coldStartHelper.awaitPublishedHolder(
                invocation = invocation,
                initialHolder = initialHolder,
                resolved = resolved,
                onDiagnostic = { methodName, code, message, cause ->
                    recordInvocationError(
                        methodName = methodName,
                        code = code,
                        message = message,
                        cause = cause,
                    )
                },
            )
        } else {
            initialHolder
        }
        if (holder != null) {
            contentProviderProxy?.let { providerProxy ->
                wrapContentProviderHolder(holder, providerProxy, invocation.method.name, resolved?.guestAuthority)
            }
        }
        return holder
    }

    private fun isLocalSlotStubAuthority(stubAuthority: String): Boolean {
        val slot = binderContext.slotIndex
        return slot >= 0 && stubAuthority.endsWith(".$STUB_PROVIDER_SUFFIX_PREFIX$slot")
    }

    private fun forceHostPackageArgs(invocation: InvocationContext) {
        val guest = binderContext.guestPackageName
        val host = binderContext.hostPackageName
        if (guest.isBlank() || guest == host) return
        for (index in invocation.args.indices) {
            if (invocation.args[index] == guest) {
                invocation.args[index] = host
            }
        }
    }

    private fun resolveAndRewriteProviderAuthority(invocation: InvocationContext): ResolvedStubProvider? {
        val delegate = contentProviderResolutionDelegate ?: return null
        val primary = findMatchingAuthority(invocation, delegate, allowGuestPackageName = false)
        return primary ?: findMatchingAuthority(invocation, delegate, allowGuestPackageName = true)
    }

    private fun findMatchingAuthority(
        invocation: InvocationContext,
        delegate: ContentProviderResolutionDelegate,
        allowGuestPackageName: Boolean,
    ): ResolvedStubProvider? {
        val stringIndices = invocation.args.indices.filter { invocation.args[it] is String }
        for (index in stringIndices) {
            val candidate = invocation.args[index] as? String ?: continue
            val isSkipped = if (allowGuestPackageName) {
                candidate != binderContext.guestPackageName ||
                    (stringIndices.size >= 2 && index == stringIndices.first())
            } else {
                shouldSkipAuthorityCandidate(candidate)
            }
            if (!isSkipped) {
                val resolved = delegate.resolveStubProvider(candidate)
                if (resolved != null) {
                    invocation.args[index] = resolved.stubAuthority
                    return resolved
                }
            }
        }
        return null
    }

    private fun shouldSkipAuthorityCandidate(candidate: String): Boolean {
        if (candidate.isBlank()) return true
        if (candidate == binderContext.hostPackageName || candidate == binderContext.guestPackageName) return true
        val hostProcessPrefix = "${binderContext.hostPackageName}:"
        val guestProcessPrefix = "${binderContext.guestPackageName}:"
        return candidate.startsWith(hostProcessPrefix) || candidate.startsWith(guestProcessPrefix)
    }

    private fun wrapContentProviderHolder(
        holder: Any,
        providerProxy: ContentProviderProxy,
        methodName: String,
        targetGuestAuthority: String?,
    ) {
        val providerResult = BinderReflection.getFieldValue(holder, holder.javaClass, "provider", SERVICE_NAME)
        val rawProvider = (providerResult as? AppResult.Success)?.data ?: return
        when (val wrapped = providerProxy.wrap(rawProvider, targetGuestAuthority = targetGuestAuthority)) {
            is AppResult.Success -> {
                val setResult = BinderReflection.setFieldValue(
                    target = holder,
                    clazz = holder.javaClass,
                    fieldName = "provider",
                    value = wrapped.data,
                    serviceName = SERVICE_NAME,
                )
                if (setResult is AppResult.Failure) {
                    recordInvocationError(
                        methodName = methodName,
                        code = BinderErrorCodes.REFLECTION_FIELD_FAILED,
                        message = "Unable to replace ContentProviderHolder.provider",
                        cause = setResult.error.cause,
                    )
                }
            }

            is AppResult.Failure -> {
                recordInvocationError(
                    methodName = methodName,
                    code = wrapped.error.code,
                    message = wrapped.error.message,
                    cause = wrapped.error.cause,
                )
            }
        }
    }

    override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? {
        val amClassResult = BinderReflection.findClass(ACTIVITY_MANAGER_CLASS, SERVICE_NAME)
        if (amClassResult is AppResult.Failure) return null
        val amClass = (amClassResult as AppResult.Success).data
        val singletonResult = BinderReflection.getFieldValue(null, amClass, "IActivityManagerSingleton", SERVICE_NAME)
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
                message = "ServiceManager hooked, but IActivityManagerSingleton.mInstance update failed",
                cause = failure.error.cause,
            )
        }
    }

    companion object {
        const val EXTRA_SERVICE_REQUIRE_FOREGROUND = "com.modlab.sandbox.extra.SERVICE_REQUIRE_FOREGROUND"
        private const val ISOLATED_STUB_CLASS_MARKER = ".StubIsolatedService\$I"
        private const val STUB_PROVIDER_SUFFIX_PREFIX = "p"
        const val SERVICE_NAME = "activity"
        const val METHOD_INTENT_SENDER_BROADCAST = "getIntentSender:broadcast"
        const val METHOD_INTENT_SENDER_ACTIVITY = "getIntentSender:activity"
        const val METHOD_INTENT_SENDER_SERVICE = "getIntentSender:service"
        private const val INTENT_SENDER_BROADCAST = 1
        private const val INTENT_SENDER_ACTIVITY = 2
        private const val INTENT_SENDER_SERVICE = 4
        private const val INTENT_SENDER_FOREGROUND_SERVICE = 5
        private const val STUB_CLASS = "android.app.IActivityManager\$Stub"
        private const val ACTIVITY_MANAGER_CLASS = "android.app.ActivityManager"
    }
}
