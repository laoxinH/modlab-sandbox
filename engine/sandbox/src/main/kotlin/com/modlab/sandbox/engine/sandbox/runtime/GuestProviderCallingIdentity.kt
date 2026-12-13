package com.modlab.sandbox.engine.sandbox.runtime

import android.content.AttributionSource
import android.content.ContentProvider
import android.os.Process
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult

/**
 * Propagates the virtual caller package identity across cross-slot `StubContentProvider$PN` calls.
 *
 * Inside a target guest slot (`:pM`), Android's Binder transport sets `StubContentProvider$PM`'s
 * calling attribution to the host package name (`com.modlab.sandbox`) while leaving the inner
 * guest [ContentProvider]'s `mCallingAttributionSource` unset (`null`). This helper temporarily
 * installs an [AttributionSource] carrying the real virtual caller package name and exposes it via
 * [currentCallerPackage] so `getCallingPackage()`, `getPackagesForUid()`, and `getNameForUid()`
 * all report consistent virtual caller identity.
 */
class GuestProviderCallingIdentity(
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
    private val hostUidProvider: () -> Int = { Process.myUid() },
) {
    fun <T> withCallingIdentity(provider: ContentProvider, callerPackage: String?, block: () -> T): T {
        val normalizedCaller = callerPackage?.trim()?.takeIf { it.isNotEmpty() } ?: return block()
        val previousCaller = activeCallerPackage.get()
        activeCallerPackage.set(normalizedCaller)
        val previousAttribution = applyProviderAttribution(provider, normalizedCaller)
        return try {
            block()
        } finally {
            restoreProviderAttribution(provider, previousAttribution)
            if (previousCaller != null) {
                activeCallerPackage.set(previousCaller)
            } else {
                activeCallerPackage.remove()
            }
        }
    }

    private fun applyProviderAttribution(provider: ContentProvider, callerPackage: String): Any? {
        val attribution = runCatching {
            AttributionSource.Builder(hostUidProvider())
                .setPackageName(callerPackage)
                .build()
        }.getOrNull() ?: return SENTINEL_UNTOUCHED
        val setter = findSetCallingAttributionMethod() ?: return SENTINEL_UNTOUCHED
        return when (val invoked = reflector.invokeMethod(setter, provider, attribution)) {
            is AppResult.Success -> invoked.data
            is AppResult.Failure -> SENTINEL_UNTOUCHED
        }
    }

    private fun restoreProviderAttribution(provider: ContentProvider, previousAttribution: Any?) {
        if (previousAttribution === SENTINEL_UNTOUCHED) return
        val setter = findSetCallingAttributionMethod() ?: return
        reflector.invokeMethod(setter, provider, previousAttribution)
    }

    private fun findSetCallingAttributionMethod() = (
        reflector.findMethod(
            ContentProvider::class.java,
            "setCallingAttributionSource",
            AttributionSource::class.java,
        ) as? AppResult.Success
        )?.data

    companion object {
        private val SENTINEL_UNTOUCHED = Any()
        private val activeCallerPackage = ThreadLocal<String?>()

        fun currentCallerPackage(): String? = activeCallerPackage.get()

        internal fun <T> withThreadLocalCallerForTest(callerPackage: String?, block: () -> T): T {
            val previous = activeCallerPackage.get()
            if (callerPackage != null) {
                activeCallerPackage.set(callerPackage)
            } else {
                activeCallerPackage.remove()
            }
            return try {
                block()
            } finally {
                if (previous != null) {
                    activeCallerPackage.set(previous)
                } else {
                    activeCallerPackage.remove()
                }
            }
        }
    }
}
