package com.modlab.sandbox.engine.xposed

/**
 * Lightweight thread-local guard allowing internal sandbox runtime forwarding (such as
 * `BinderLoopbackDispatcher` forwarding through real `IXxx$Stub$Proxy` instances) to bypass
 * user Xposed module interceptor chains and invoke the original `backup` method directly.
 *
 * Ensures user Xposed modules hooking framework `Stub$Proxy` methods fire exactly once on the
 * outer application call without re-entry recursion during Stub loopback forwarding.
 */
object XposedInternalBypass {
    private val depth = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }

    fun isBypassed(): Boolean = (depth.get() ?: 0) > 0

    inline fun <T> runBypassed(block: () -> T): T {
        enter()
        return try {
            block()
        } finally {
            exit()
        }
    }

    @PublishedApi
    internal fun enter() {
        depth.set((depth.get() ?: 0) + 1)
    }

    @PublishedApi
    internal fun exit() {
        val current = depth.get() ?: 0
        if (current <= 1) {
            depth.remove()
        } else {
            depth.set(current - 1)
        }
    }
}
