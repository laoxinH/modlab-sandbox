package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * System service proxy for `shortcut` (`IShortcutService`) targeting Android 15-17+.
 *
 * Virtualizes guest shortcut mutations so guest `ShortcutInfo` objects cannot trigger
 * `SecurityException: Calling package name mismatch` or pollute the host launcher icon,
 * while rewriting package arguments on read/query calls via [com.modlab.sandbox.engine.binder.TypeBasedArgRewriter].
 */
class ShortcutManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    init {
        registerInterceptors(
            "setDynamicShortcuts",
            "addDynamicShortcuts",
            "updateShortcuts",
            "requestPinShortcut",
            "pushDynamicShortcut",
            "removeDynamicShortcuts",
            "removeAllDynamicShortcuts",
            "removeLongLivedShortcuts",
            "disableShortcuts",
            "enableShortcuts",
            "reportShortcutUsed",
            interceptor = MethodInterceptor { interceptShortcutMutation(it) },
        )
        registerInterceptors(
            "getShortcuts",
            "getDynamicShortcuts",
            "getManifestShortcuts",
            "getPinnedShortcuts",
            "getIconMaxWidth",
            "getIconMaxHeight",
            "getMaxShortcutCountPerActivity",
            "isRateLimitingActive",
            "isRequestPinShortcutSupported",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    private fun interceptShortcutMutation(invocation: InvocationContext): Any? {
        val returnType = invocation.method.returnType
        return if (returnType == Boolean::class.javaPrimitiveType || returnType == Boolean::class.javaObjectType) {
            true
        } else {
            null
        }
    }

    companion object {
        const val SERVICE_NAME = "shortcut"
        private const val STUB_CLASS = "android.content.pm.IShortcutService\$Stub"
    }
}
