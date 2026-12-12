package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.engine.binder.ActivityLaunchCallback
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerProxy
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds the single process-wide [ActivityThreadHandlerProxy] shared between early guest-slot
 * hook installation and Step 3 Binder bootstrap so `ActivityThread.mH.mCallback` is never wrapped twice.
 */
@Singleton
class SharedActivityThreadHandlerHolder @Inject constructor() {
    private val proxyRef = AtomicReference<ActivityThreadHandlerProxy?>(null)

    fun current(): ActivityThreadHandlerProxy? = proxyRef.get()

    fun getOrCreate(
        context: BinderContext,
        callback: ActivityLaunchCallback,
        factory: (BinderContext, ActivityLaunchCallback) -> ActivityThreadHandlerProxy,
    ): ActivityThreadHandlerProxy {
        proxyRef.get()?.let { existing ->
            existing.launchCallback = callback
            return existing
        }
        val created = factory(context, callback)
        return if (proxyRef.compareAndSet(null, created)) {
            created
        } else {
            requireNotNull(proxyRef.get()).also { it.launchCallback = callback }
        }
    }

    fun rememberIfAbsent(proxy: ActivityThreadHandlerProxy) {
        proxyRef.compareAndSet(null, proxy)
    }
}
