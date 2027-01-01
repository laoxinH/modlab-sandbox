package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.IBinder
import android.os.Message
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.ActivityLaunchCallback
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderHookResult
import com.modlab.sandbox.engine.binder.BinderProxyState
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.LaunchActivityEvent
import com.modlab.sandbox.engine.binder.LaunchActivityResolution
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Reflection adapter for Android 15+ `ActivityThread.mH`, `ClientTransaction`, and `LaunchActivityItem`.
 */
interface ActivityThreadHandlerAdapter {
    fun resolveMainHandler(): AppResult<Handler>

    fun resolveExecuteTransactionWhat(): Int

    fun getHandlerCallback(handler: Handler): AppResult<Handler.Callback?>

    fun setHandlerCallback(handler: Handler, callback: Handler.Callback?): AppResult<Unit>

    fun extractLaunchActivityItem(clientTransaction: Any): Any?

    fun readLaunchEvent(clientTransaction: Any, launchItem: Any): LaunchActivityEvent

    fun applyRewrite(launchItem: Any, intent: Intent?, activityInfo: ActivityInfo?): AppResult<Unit>

    fun requeueMessage(handler: Handler, message: Message): Boolean

    fun isHostStubServiceMessage(message: Message, hostPackageName: String): Boolean = false
}

internal object DefaultActivityThreadHandlerAdapter : ActivityThreadHandlerAdapter {
    private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
    private const val ACTIVITY_THREAD_H_CLASS = "android.app.ActivityThread\$H"
    private const val LAUNCH_ACTIVITY_ITEM_CLASS = "android.app.servertransaction.LaunchActivityItem"
    private const val DEFAULT_EXECUTE_TRANSACTION_WHAT = 159

    override fun resolveMainHandler(): AppResult<Handler> = when (
        val atClassResult = BinderReflection.findClass(
            ACTIVITY_THREAD_CLASS,
            ActivityThreadHandlerProxy.SERVICE_NAME,
        )
    ) {
        is AppResult.Failure -> atClassResult
        is AppResult.Success -> resolveHandlerFromActivityThreadClass(atClassResult.data)
    }

    private fun resolveHandlerFromActivityThreadClass(atClass: Class<*>): AppResult<Handler> {
        val threadResult = BinderReflection.invokeMethod(
            target = null,
            clazz = atClass,
            methodName = "currentActivityThread",
            paramTypes = emptyArray(),
            args = emptyArray(),
            serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
        )
        return when (threadResult) {
            is AppResult.Failure -> threadResult

            is AppResult.Success -> {
                val activityThread = threadResult.data
                if (activityThread != null) {
                    resolveHandlerField(atClass, activityThread)
                } else {
                    missingError("currentActivityThread", "ActivityThread.currentActivityThread() returned null")
                }
            }
        }
    }

    override fun resolveExecuteTransactionWhat(): Int {
        val hClassResult = BinderReflection.findClass(ACTIVITY_THREAD_H_CLASS, ActivityThreadHandlerProxy.SERVICE_NAME)
        val hClass = (hClassResult as? AppResult.Success)?.data ?: return DEFAULT_EXECUTE_TRANSACTION_WHAT
        val valueResult = BinderReflection.getFieldValue(
            target = null,
            clazz = hClass,
            fieldName = "EXECUTE_TRANSACTION",
            serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
        )
        return (valueResult as? AppResult.Success)?.data as? Int ?: DEFAULT_EXECUTE_TRANSACTION_WHAT
    }

    override fun getHandlerCallback(handler: Handler): AppResult<Handler.Callback?> {
        val result = BinderReflection.getFieldValue(
            target = handler,
            clazz = Handler::class.java,
            fieldName = "mCallback",
            serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
        )
        return when (result) {
            is AppResult.Failure -> result
            is AppResult.Success -> AppResult.Success(result.data as? Handler.Callback)
        }
    }

    override fun setHandlerCallback(handler: Handler, callback: Handler.Callback?): AppResult<Unit> =
        BinderReflection.setFieldValue(
            target = handler,
            clazz = Handler::class.java,
            fieldName = "mCallback",
            value = callback,
            serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
        )

    override fun extractLaunchActivityItem(clientTransaction: Any): Any? {
        val items = readTransactionItems(clientTransaction) ?: return null
        return items.firstOrNull { item -> item != null && item.javaClass.name == LAUNCH_ACTIVITY_ITEM_CLASS }
    }

    override fun readLaunchEvent(clientTransaction: Any, launchItem: Any): LaunchActivityEvent {
        val itemClass = launchItem.javaClass
        val intent = readFieldOrNull(launchItem, itemClass, "mIntent") as? Intent
        val info = readFieldOrNull(launchItem, itemClass, "mInfo") as? ActivityInfo
        val token = readFieldOrNull(launchItem, itemClass, "mActivityToken") as? IBinder
            ?: readFieldOrNull(clientTransaction, clientTransaction.javaClass, "mActivityToken") as? IBinder
        return LaunchActivityEvent(intent = intent, activityInfo = info, activityToken = token)
    }

    override fun applyRewrite(launchItem: Any, intent: Intent?, activityInfo: ActivityInfo?): AppResult<Unit> {
        val itemClass = launchItem.javaClass
        if (intent != null) {
            val intentResult = BinderReflection.setFieldValue(
                target = launchItem,
                clazz = itemClass,
                fieldName = "mIntent",
                value = intent,
                serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
            )
            if (intentResult is AppResult.Failure) return intentResult
        }
        if (activityInfo != null) {
            val infoResult = BinderReflection.setFieldValue(
                target = launchItem,
                clazz = itemClass,
                fieldName = "mInfo",
                value = activityInfo,
                serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
            )
            if (infoResult is AppResult.Failure) return infoResult
        }
        return AppResult.Success(Unit)
    }

    override fun requeueMessage(handler: Handler, message: Message): Boolean =
        handler.sendMessageAtFrontOfQueue(Message.obtain(message))

    override fun isHostStubServiceMessage(message: Message, hostPackageName: String): Boolean =
        ActivityThreadServiceMessageGuard.isHostStubServiceMessage(message, hostPackageName)

    private fun resolveHandlerField(atClass: Class<*>, activityThread: Any): AppResult<Handler> {
        val fieldResult = BinderReflection.getFieldValue(
            target = activityThread,
            clazz = atClass,
            fieldName = "mH",
            serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
        )
        return when (fieldResult) {
            is AppResult.Failure -> fieldResult

            is AppResult.Success -> {
                val handler = fieldResult.data as? Handler
                if (handler != null) {
                    AppResult.Success(handler)
                } else {
                    missingError("mH", "ActivityThread.mH is null or not a Handler")
                }
            }
        }
    }

    internal fun readTransactionItems(clientTransaction: Any): List<*>? {
        val txClass = clientTransaction.javaClass
        val android15Items = (readFieldOrNull(clientTransaction, txClass, "mTransactionItems") as? List<*>)
            ?.takeIf { it.isNotEmpty() }
        return android15Items ?: readFieldOrNull(clientTransaction, txClass, "mActivityCallbacks") as? List<*>
    }

    private fun readFieldOrNull(target: Any, clazz: Class<*>, fieldName: String): Any? = (
        BinderReflection.getFieldValue(target, clazz, fieldName, ActivityThreadHandlerProxy.SERVICE_NAME)
            as? AppResult.Success
        )?.data

    private fun missingError(methodName: String, message: String): AppResult.Failure = AppResult.Failure(
        EngineError.Binder(
            serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
            methodName = methodName,
            code = BinderErrorCodes.HANDLER_HOOK_FAILED,
            message = message,
        ),
    )
}

/**
 * Intercepts Android 15+ `ActivityThread.mH` `EXECUTE_TRANSACTION` messages containing `LaunchActivityItem`.
 *
 * Exposes [launchCallback] for `engine:sandbox` to swap stub activities back to real guest activities.
 */
class ActivityThreadHandlerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
    private val handlerAdapter: ActivityThreadHandlerAdapter = DefaultActivityThreadHandlerAdapter,
    initialCallback: ActivityLaunchCallback = ActivityLaunchCallback.PASS_THROUGH,
    initialNewIntentUnwrapper: NewIntentUnwrapper? = null,
    initialPermissionResultRewriter: PermissionResultTransactionRewriter? = null,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
),
    Handler.Callback {
    private val launchCallbackRef = AtomicReference(initialCallback)
    private val newIntentUnwrapperRef = AtomicReference(initialNewIntentUnwrapper)
    private val permissionResultRewriterRef = AtomicReference(initialPermissionResultRewriter)
    private val guestClassLoaderRef = AtomicReference<ClassLoader?>(null)
    private val handlingMessage = AtomicBoolean(false)
    private val callbackLock = Any()
    private val displacedCallbacks = CopyOnWriteArrayList<Handler.Callback>()

    @Volatile
    private var hookedHandler: Handler? = null

    @Volatile
    private var executeTransactionWhat: Int = DEFAULT_EXECUTE_TRANSACTION_WHAT

    var launchCallback: ActivityLaunchCallback
        get() = launchCallbackRef.get()
        set(value) {
            launchCallbackRef.set(value)
        }

    var newIntentUnwrapper: NewIntentUnwrapper?
        get() = newIntentUnwrapperRef.get()
        set(value) {
            newIntentUnwrapperRef.set(value)
        }

    var permissionResultRewriter: PermissionResultTransactionRewriter?
        get() = permissionResultRewriterRef.get()
        set(value) {
            permissionResultRewriterRef.set(value)
        }

    var guestClassLoader: ClassLoader?
        get() = guestClassLoaderRef.get()
        set(value) {
            guestClassLoaderRef.set(value)
        }

    override fun install(): BinderHookResult = when (val handlerResult = handlerAdapter.resolveMainHandler()) {
        is AppResult.Failure -> failFromResult(handlerResult)
        is AppResult.Success -> installOnHandler(handlerResult.data)
    }

    /**
     * Ensures this proxy remains at the front of `ActivityThread.mH.mCallback` if guest code or
     * third-party SDKs replaced `mCallback` after bootstrap (e.g. crash-protection hooks).
     *
     * @return `true` if `mCallback` had been displaced and was re-seated; `false` otherwise.
     */
    fun ensureFrontmostCallback(): Boolean {
        val handler = hookedHandler
            ?: (handlerAdapter.resolveMainHandler() as? AppResult.Success)?.data
            ?: return false
        return synchronized(callbackLock) {
            val current = (handlerAdapter.getHandlerCallback(handler) as? AppResult.Success)?.data
            if (current === this) {
                false
            } else {
                recordDisplacedCallbackLocked(current)
                val replaced = handlerAdapter.setHandlerCallback(handler, this) is AppResult.Success
                if (replaced) hookedHandler = handler
                replaced
            }
        }
    }

    private fun installOnHandler(handler: Handler): BinderHookResult = synchronized(callbackLock) {
        if (state == BinderProxyState.INSTALLED && hookedHandler === handler) {
            BinderHookResult.Installed(serviceName)
        } else {
            when (val existingResult = handlerAdapter.getHandlerCallback(handler)) {
                is AppResult.Failure -> failFromResult(existingResult)
                is AppResult.Success -> mountCallback(handler, existingResult.data)
            }
        }
    }

    private fun mountCallback(handler: Handler, existing: Handler.Callback?): BinderHookResult {
        executeTransactionWhat = handlerAdapter.resolveExecuteTransactionWhat()
        hookedHandler = handler
        if (existing === this) {
            proxyInstance = this
            return markInstalled()
        }
        recordDisplacedCallbackLocked(existing)
        return when (val setResult = handlerAdapter.setHandlerCallback(handler, this)) {
            is AppResult.Failure -> failFromResult(setResult)

            is AppResult.Success -> {
                proxyInstance = this
                markInstalled()
            }
        }
    }

    private fun recordDisplacedCallbackLocked(callback: Handler.Callback?) {
        if (callback == null || callback === this) return
        if (displacedCallbacks.none { it === callback }) {
            displacedCallbacks.add(0, callback)
        }
    }

    override fun handleMessage(msg: Message): Boolean {
        if (!handlingMessage.compareAndSet(false, true)) return false
        return try {
            when {
                msg.what == executeTransactionWhat && handleExecuteTransaction(msg) -> true
                handlerAdapter.isHostStubServiceMessage(msg, binderContext.hostPackageName) -> false
                else -> displacedCallbacks.any { it.handleMessage(msg) }
            }
        } finally {
            handlingMessage.set(false)
        }
    }

    private fun handleExecuteTransaction(msg: Message): Boolean {
        val clientTransaction = msg.obj ?: return false
        val guestLoader = guestClassLoaderRef.get()
        NewIntentTransactionUnwrapper.unwrapTransaction(clientTransaction, newIntentUnwrapperRef.get(), guestLoader)
        permissionResultRewriterRef.get()?.rewriteTransaction(clientTransaction)
        val launchItem = handlerAdapter.extractLaunchActivityItem(clientTransaction) ?: return false
        val event = handlerAdapter.readLaunchEvent(clientTransaction, launchItem)
        val resolution = invokeLaunchCallback(event)
        return resolution != null && applyResolution(msg, launchItem, resolution)
    }

    private fun invokeLaunchCallback(event: LaunchActivityEvent): LaunchActivityResolution? = try {
        launchCallbackRef.get().onLaunchActivity(event)
    } catch (ex: Exception) {
        recordInvocationError(
            methodName = "onLaunchActivity",
            code = BinderErrorCodes.LAUNCH_CALLBACK_FAILED,
            message = "ActivityLaunchCallback threw an exception: ${ex.message}",
            cause = ex,
        )
        null
    }

    private fun applyResolution(msg: Message, launchItem: Any, resolution: LaunchActivityResolution): Boolean =
        when (resolution) {
            LaunchActivityResolution.PassThrough -> false

            is LaunchActivityResolution.Rewrite -> {
                writeRewriteResult(launchItem, resolution.targetIntent, resolution.targetActivityInfo)
                false
            }

            is LaunchActivityResolution.DeferAndRequeue -> {
                writeRewriteResult(launchItem, resolution.updatedIntent, resolution.updatedActivityInfo)
                val handler = hookedHandler
                handler != null && handlerAdapter.requeueMessage(handler, msg)
            }
        }

    private fun writeRewriteResult(launchItem: Any, intent: Intent?, activityInfo: ActivityInfo?) {
        val guestLoader = guestClassLoaderRef.get()
        if (intent != null && guestLoader != null) {
            runCatching { intent.setExtrasClassLoader(guestLoader) }
        }
        val writeResult = handlerAdapter.applyRewrite(launchItem, intent, activityInfo)
        if (writeResult is AppResult.Failure) {
            recordInvocationError(
                methodName = "applyRewrite",
                code = writeResult.error.code,
                message = writeResult.error.message,
                cause = writeResult.error.cause,
            )
        }
    }

    companion object {
        const val SERVICE_NAME = "activity_thread_h"
        private const val DEFAULT_EXECUTE_TRANSACTION_WHAT = 159
    }
}
