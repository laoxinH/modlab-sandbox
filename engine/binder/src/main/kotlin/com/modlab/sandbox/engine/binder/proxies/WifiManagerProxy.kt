package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.RewriteArgsInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook

/**
 * System service proxy for `wifi` (`android.net.wifi.IWifiManager`) targeting Android 15-17+.
 *
 * Rewrites guest calling package names and `AttributionSource` arguments via
 * [com.modlab.sandbox.engine.binder.TypeBasedArgRewriter] so `WifiManager.getConnectionInfo`
 * and related queries pass UID-package verification without `SecurityException`.
 */
class WifiManagerProxy(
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
            "getConnectionInfo",
            "getScanResults",
            "startScan",
            "getConfiguredNetworks",
            "getPrivilegedConfiguredNetworks",
            "getCurrentNetwork",
            "getWifiEnabledState",
            interceptor = RewriteArgsInterceptor(),
        )
    }

    companion object {
        const val SERVICE_NAME = "wifi"
        private const val STUB_CLASS = "android.net.wifi.IWifiManager\$Stub"
    }
}
