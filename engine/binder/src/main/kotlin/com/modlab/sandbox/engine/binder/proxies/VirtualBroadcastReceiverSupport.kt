package com.modlab.sandbox.engine.binder.proxies

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderReflection
import java.lang.ref.WeakReference

/**
 * Preserves Android 14+ `BroadcastReceiver.getSentFromPackage()` fidelity for broadcasts routed
 * between sibling virtual apps inside the same sandbox host UID.
 *
 * Sender side stamps [EXTRA_SENT_FROM_PACKAGE] onto sibling-targeted virtual broadcast intents;
 * receiver side wraps `LoadedApk.ReceiverDispatcher.mReceiver` (leaving `LoadedApk.mReceivers`
 * lookup keys intact for `unregisterReceiver`) to strip the internal extra and patch
 * `BroadcastReceiver.PendingResult.mSentFromPackage` before forwarding `onReceive`.
 */
object VirtualBroadcastReceiverSupport {
    const val EXTRA_SENT_FROM_PACKAGE: String = "com.modlab.sandbox.internal.EXTRA_SENT_FROM_PACKAGE"

    private const val SERVICE_NAME = "activity"
    private const val INNER_RECEIVER_MARKER = "ReceiverDispatcher\$InnerReceiver"
    private const val FIELD_DISPATCHER = "mDispatcher"
    private const val FIELD_RECEIVER = "mReceiver"
    private const val FIELD_PENDING_RESULT = "mPendingResult"
    private const val FIELD_SENT_FROM_PACKAGE = "mSentFromPackage"

    /**
     * Locates `LoadedApk.ReceiverDispatcher.InnerReceiver` by runtime class signature in
     * `registerReceiver*` arguments and wraps its `mReceiver` field once.
     */
    fun wrapRegisteredReceiver(args: Array<Any?>): Boolean {
        val innerReceiver = args.firstOrNull { arg ->
            arg != null && arg.javaClass.name.contains(INNER_RECEIVER_MARKER)
        } ?: return false
        return wrapInnerReceiverDispatcher(innerReceiver)
    }

    internal fun wrapInnerReceiverDispatcher(innerReceiver: Any): Boolean {
        val dispatcher = resolveDispatcher(innerReceiver) ?: return false
        val receiverResult = BinderReflection.getFieldValue(
            target = dispatcher,
            clazz = dispatcher.javaClass,
            fieldName = FIELD_RECEIVER,
            serviceName = SERVICE_NAME,
        )
        val original = (receiverResult as? AppResult.Success)?.data as? BroadcastReceiver ?: return false
        return if (original is VirtualBroadcastReceiverWrapper) {
            true
        } else {
            val wrapped = VirtualBroadcastReceiverWrapper(delegate = original)
            BinderReflection.setFieldValue(
                target = dispatcher,
                clazz = dispatcher.javaClass,
                fieldName = FIELD_RECEIVER,
                value = wrapped,
                serviceName = SERVICE_NAME,
            ) is AppResult.Success
        }
    }

    private fun resolveDispatcher(innerReceiver: Any): Any? {
        val dispatcherRefResult = BinderReflection.getFieldValue(
            target = innerReceiver,
            clazz = innerReceiver.javaClass,
            fieldName = FIELD_DISPATCHER,
            serviceName = SERVICE_NAME,
        )
        val rawDispatcherRef = (dispatcherRefResult as? AppResult.Success)?.data ?: return null
        return (rawDispatcherRef as? WeakReference<*>)?.get() ?: rawDispatcherRef
    }

    internal fun patchPendingResultSender(pendingResult: Any?, virtualSenderPackage: String): Boolean {
        if (pendingResult == null || virtualSenderPackage.isBlank()) return false
        return BinderReflection.setFieldValue(
            target = pendingResult,
            clazz = pendingResult.javaClass,
            fieldName = FIELD_SENT_FROM_PACKAGE,
            value = virtualSenderPackage,
            serviceName = SERVICE_NAME,
        ) is AppResult.Success
    }

    internal fun readPendingResultField(receiver: BroadcastReceiver): Any? = (
        BinderReflection.getFieldValue(
            target = receiver,
            clazz = BroadcastReceiver::class.java,
            fieldName = FIELD_PENDING_RESULT,
            serviceName = SERVICE_NAME,
        ) as? AppResult.Success
        )?.data

    internal fun writePendingResultField(receiver: BroadcastReceiver, pendingResult: Any?) {
        BinderReflection.setFieldValue(
            target = receiver,
            clazz = BroadcastReceiver::class.java,
            fieldName = FIELD_PENDING_RESULT,
            value = pendingResult,
            serviceName = SERVICE_NAME,
        )
    }

    /**
     * Implemented by internal receiver adapters that carry an explicit guest [ClassLoader] so
     * [VirtualBroadcastReceiverWrapper] can bind `Intent.setExtrasClassLoader` before unparceling.
     */
    interface GuestClassLoaderAware {
        fun guestClassLoader(): ClassLoader?
    }

    internal fun resolveGuestClassLoader(delegate: BroadcastReceiver, context: Context?): ClassLoader? {
        val hostLoader = VirtualBroadcastReceiverSupport::class.java.classLoader
        if (delegate is GuestClassLoaderAware) {
            val explicit = delegate.guestClassLoader()
            if (isGuestClassLoader(explicit, hostLoader)) return explicit
        }
        val delegateLoader = delegate.javaClass.classLoader
        if (isGuestClassLoader(delegateLoader, hostLoader)) {
            return delegateLoader
        }
        val contextLoader = runCatching { context?.classLoader }.getOrNull()
        return contextLoader.takeIf { isGuestClassLoader(it, hostLoader) }
    }

    private fun isGuestClassLoader(candidate: ClassLoader?, hostLoader: ClassLoader?): Boolean {
        if (candidate == null || candidate === hostLoader) return false
        val systemLoader = runCatching { ClassLoader.getSystemClassLoader() }.getOrNull()
        val bootLoader = String::class.java.classLoader
        return candidate !== systemLoader && candidate !== bootLoader
    }

    internal class VirtualBroadcastReceiverWrapper(val delegate: BroadcastReceiver) : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val pendingResult = readPendingResultField(this)
            bindGuestExtrasClassLoader(context, intent)
            val virtualSender = extractAndStripVirtualSender(intent)
            if (!virtualSender.isNullOrBlank()) {
                patchPendingResultSender(pendingResult, virtualSender)
            }
            writePendingResultField(delegate, pendingResult)
            try {
                delegate.onReceive(context, intent)
            } finally {
                // Propagate goAsync() / clearPendingResult state back to the wrapper so
                // ReceiverDispatcher.Args does not finish an asynchronously held PendingResult.
                val updatedPending = readPendingResultField(delegate)
                writePendingResultField(this, updatedPending)
            }
        }

        private fun bindGuestExtrasClassLoader(context: Context?, intent: Intent?) {
            if (intent == null) return
            val guestLoader = resolveGuestClassLoader(delegate, context) ?: return
            runCatching { intent.setExtrasClassLoader(guestLoader) }
        }

        private fun extractAndStripVirtualSender(intent: Intent?): String? {
            if (intent == null) return null
            return runCatching {
                if (!intent.hasExtra(EXTRA_SENT_FROM_PACKAGE)) return null
                val sender = intent.getStringExtra(EXTRA_SENT_FROM_PACKAGE)
                intent.removeExtra(EXTRA_SENT_FROM_PACKAGE)
                sender
            }.getOrNull()
        }
    }
}
