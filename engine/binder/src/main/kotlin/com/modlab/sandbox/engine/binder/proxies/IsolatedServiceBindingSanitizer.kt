package com.modlab.sandbox.engine.binder.proxies

import android.app.BackgroundServiceStartNotAllowedException
import android.content.Intent
import java.lang.reflect.Method

/**
 * Type-based sanitizer for `IActivityManager.bindServiceInstance` / `bindIsolatedService` and
 * safe unwrapping of background `startService` restrictions.
 */
internal object IsolatedServiceBindingSanitizer {
    private const val ISERVICE_CONNECTION_CLASS = "android.app.IServiceConnection"
    private const val INNER_CONNECTION_MARKER = "ServiceDispatcher\$InnerConnection"
    private const val MAX_CAUSE_UNWRAP_DEPTH = 6

    fun clearInstanceNameForVirtualStub(method: Method, args: Array<Any?>): Boolean {
        val instanceNameIndex = findInstanceNameIndex(method, args)
        val existing = if (instanceNameIndex >= 0) args[instanceNameIndex] as? String else null
        return if (!existing.isNullOrEmpty()) {
            args[instanceNameIndex] = null
            true
        } else {
            false
        }
    }

    fun unwrapBackgroundStartException(error: Throwable): BackgroundServiceStartNotAllowedException? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_UNWRAP_DEPTH) {
            if (current is BackgroundServiceStartNotAllowedException) return current
            current = current.cause
            depth++
        }
        return null
    }

    private fun findInstanceNameIndex(method: Method, args: Array<Any?>): Int {
        val name = method.name
        val paramTypes = method.parameterTypes
        val isIsolatedBind = name.startsWith("bindServiceInstance") || name.startsWith("bindIsolatedService")
        val anchorIndex = if (isIsolatedBind && paramTypes.size == args.size) findAnchorIndex(paramTypes, args) else -1
        if (anchorIndex < 0) {
            return -1
        }
        val stringIndicesAfterAnchor = ((anchorIndex + 1) until paramTypes.size)
            .filter { idx -> paramTypes[idx] == String::class.java }
        // In AOSP IActivityManager.bindServiceInstance / bindIsolatedService, the parameters after
        // IServiceConnection contain at least two Strings: (instanceName, callingPackage).
        return if (stringIndicesAfterAnchor.size >= 2) stringIndicesAfterAnchor.first() else -1
    }

    private fun findAnchorIndex(paramTypes: Array<Class<*>>, args: Array<Any?>): Int {
        val connectionIdx = paramTypes.indices.firstOrNull { idx ->
            paramTypes[idx].name == ISERVICE_CONNECTION_CLASS ||
                args[idx]?.javaClass?.name?.contains(INNER_CONNECTION_MARKER) == true
        }
        if (connectionIdx != null) {
            return connectionIdx
        }
        return paramTypes.indexOfFirst { it == Intent::class.java }
    }
}
