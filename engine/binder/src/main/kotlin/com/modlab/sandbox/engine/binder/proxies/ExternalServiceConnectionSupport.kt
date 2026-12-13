package com.modlab.sandbox.engine.binder.proxies

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.BinderReflection
import java.lang.ref.WeakReference

/**
 * Wraps `LoadedApk.ServiceDispatcher.mConnection` in-place for external (non-virtual)
 * `bindService*` calls so `IServiceConnection` identity and `unbindService` lookup keys stay
 * untouched while returned `IGmsServiceBroker` binders are safely proxied.
 */
object ExternalServiceConnectionSupport {
    private const val SERVICE_NAME = "activity"
    private const val INNER_CONNECTION_MARKER = "ServiceDispatcher\$InnerConnection"
    private const val FIELD_DISPATCHER = "mDispatcher"
    private const val FIELD_CONNECTION = "mConnection"

    fun wrapExternalServiceConnection(
        args: Array<Any?>,
        hostPackageName: String,
        guestPackageName: String,
        onDiagnostic: (EngineError.Binder) -> Unit = {},
    ): Boolean {
        if (hostPackageName.isBlank() || guestPackageName.isBlank() || hostPackageName == guestPackageName) {
            return false
        }
        val innerConnection = args.firstOrNull { arg ->
            arg != null && arg.javaClass.name.contains(INNER_CONNECTION_MARKER)
        } ?: return false
        return wrapInnerConnectionDispatcher(innerConnection, hostPackageName, guestPackageName, onDiagnostic)
    }

    internal fun wrapInnerConnectionDispatcher(
        innerConnection: Any,
        hostPackageName: String,
        guestPackageName: String,
        onDiagnostic: (EngineError.Binder) -> Unit = {},
    ): Boolean {
        val dispatcher = resolveDispatcher(innerConnection) ?: return false
        val connResult = BinderReflection.getFieldValue(
            target = dispatcher,
            clazz = dispatcher.javaClass,
            fieldName = FIELD_CONNECTION,
            serviceName = SERVICE_NAME,
        )
        val original = (connResult as? AppResult.Success)?.data as? ServiceConnection ?: return false
        return if (original is ExternalServiceConnectionWrapper) {
            true
        } else {
            val wrapped = ExternalServiceConnectionWrapper(
                delegate = original,
                hostPackageName = hostPackageName,
                guestPackageName = guestPackageName,
                onDiagnostic = onDiagnostic,
            )
            BinderReflection.setFieldValue(
                target = dispatcher,
                clazz = dispatcher.javaClass,
                fieldName = FIELD_CONNECTION,
                value = wrapped,
                serviceName = SERVICE_NAME,
            ) is AppResult.Success
        }
    }

    private fun resolveDispatcher(innerConnection: Any): Any? {
        val dispatcherRefResult = BinderReflection.getFieldValue(
            target = innerConnection,
            clazz = innerConnection.javaClass,
            fieldName = FIELD_DISPATCHER,
            serviceName = SERVICE_NAME,
        )
        val rawDispatcherRef = (dispatcherRefResult as? AppResult.Success)?.data ?: return null
        return (rawDispatcherRef as? WeakReference<*>)?.get() ?: rawDispatcherRef
    }
}

internal class ExternalServiceConnectionWrapper(
    private val delegate: ServiceConnection,
    private val hostPackageName: String,
    private val guestPackageName: String,
    private val onDiagnostic: (EngineError.Binder) -> Unit = {},
) : ServiceConnection {
    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
        val effectiveService = if (service != null && GmsServiceBrokerBinderProxy.isGmsServiceBroker(service)) {
            GmsServiceBrokerBinderProxy(
                delegate = service,
                hostPackageName = hostPackageName,
                guestPackageName = guestPackageName,
                onDiagnostic = onDiagnostic,
            )
        } else {
            service
        }
        delegate.onServiceConnected(name, effectiveService)
    }

    override fun onServiceDisconnected(name: ComponentName?) {
        delegate.onServiceDisconnected(name)
    }

    override fun onBindingDied(name: ComponentName?) {
        delegate.onBindingDied(name)
    }

    override fun onNullBinding(name: ComponentName?) {
        delegate.onNullBinding(name)
    }
}
