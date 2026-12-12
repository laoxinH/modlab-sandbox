package com.modlab.sandbox.engine.binder.proxies

import android.os.LocaleList
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import java.util.concurrent.ConcurrentHashMap

/**
 * System service proxy for `locale` (`android.app.ILocaleManager`) targeting Android 15-17+.
 *
 * Isolates per-app language preferences (`setApplicationLocales` / `getApplicationLocales`) inside
 * the guest slot so guest apps never trigger `SecurityException: CHANGE_CONFIGURATION` and never
 * mutate the host sandbox's own per-app locale.
 */
class LocaleManagerProxy(
    binderContext: BinderContext,
    serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
) : AbstractBinderProxy(
    serviceName = SERVICE_NAME,
    binderContext = binderContext,
    serviceManagerHook = serviceManagerHook,
) {
    override val stubClassName: String = STUB_CLASS

    private val guestLocalesByPackage = ConcurrentHashMap<String, Any>()

    init {
        registerInterceptor("setApplicationLocales", MethodInterceptor { interceptSetApplicationLocales(it) })
        registerInterceptor("getApplicationLocales", MethodInterceptor { interceptGetApplicationLocales(it) })
        registerInterceptors(
            "setOverrideLocaleConfig",
            "getOverrideLocaleConfig",
            "getSystemLocales",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    private fun interceptSetApplicationLocales(invocation: InvocationContext): Any? {
        val pkg = invocation.firstArgOfType(String::class.java)
        val localeList = invocation.firstArgOfType(LocaleList::class.java)
        if (pkg == binderContext.guestPackageName || pkg.isNullOrBlank()) {
            if (localeList != null) {
                guestLocalesByPackage[binderContext.guestPackageName] = localeList
            } else {
                guestLocalesByPackage.remove(binderContext.guestPackageName)
            }
            return null
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    private fun interceptGetApplicationLocales(invocation: InvocationContext): Any? {
        val pkg = invocation.firstArgOfType(String::class.java)
        if (pkg == binderContext.guestPackageName) {
            guestLocalesByPackage[pkg]?.let { return it }
        }
        invocation.rewriteArgs()
        return invocation.proceed()
    }

    companion object {
        const val SERVICE_NAME = "locale"
        private const val STUB_CLASS = "android.app.ILocaleManager\$Stub"
    }
}
