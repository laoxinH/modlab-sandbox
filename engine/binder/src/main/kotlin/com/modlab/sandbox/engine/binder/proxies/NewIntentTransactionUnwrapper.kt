package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderReflection

/**
 * Optional callback plugged by `engine:sandbox` to unwrap stub-wrapped `Intent`s delivered via
 * `NewIntentItem` (`Activity.onNewIntent`) on Android 15-17+.
 */
fun interface NewIntentUnwrapper {
    fun unwrap(intent: Intent): Intent?
}

/**
 * Inspects Android 15-17 `ClientTransaction` items for `NewIntentItem` entries and unwraps any
 * ModLab stub-wrapped `ReferrerIntent`s in-place so `Activity.onNewIntent(intent)` receives the
 * authentic guest `Intent` and extras (e.g. notification `PendingIntent` payloads and deep links).
 */
internal object NewIntentTransactionUnwrapper {
    private const val NEW_INTENT_ITEM_CLASS = "android.app.servertransaction.NewIntentItem"
    private const val REFERRER_INTENT_CLASS = "com.android.internal.content.ReferrerIntent"

    fun unwrapTransaction(
        clientTransaction: Any,
        unwrapper: NewIntentUnwrapper?,
        guestClassLoader: ClassLoader? = null,
    ): Int {
        if (unwrapper == null && guestClassLoader == null) return 0
        val items = readTransactionItems(clientTransaction) ?: return 0
        var unwrappedCount = 0
        for (item in items) {
            if (item != null && item.javaClass.name == NEW_INTENT_ITEM_CLASS) {
                unwrappedCount += unwrapNewIntentItem(item, unwrapper, guestClassLoader)
            }
        }
        return unwrappedCount
    }

    @Suppress("UNCHECKED_CAST")
    internal fun unwrapNewIntentItem(
        newIntentItem: Any,
        unwrapper: NewIntentUnwrapper?,
        guestClassLoader: ClassLoader? = null,
    ): Int {
        val rawList = readFieldOrNull(newIntentItem, newIntentItem.javaClass, "mIntents") as? MutableList<Any?>
            ?: return 0
        var count = 0
        for (index in rawList.indices) {
            val existing = rawList[index] as? Intent ?: continue
            val targetIntent = unwrapper?.let { runCatching { it.unwrap(existing) }.getOrNull() }
            if (targetIntent != null) {
                bindExtrasClassLoader(targetIntent, guestClassLoader)
                val delivered = preserveReferrerIfNeeded(existing, targetIntent)
                bindExtrasClassLoader(delivered, guestClassLoader)
                rawList[index] = delivered
                count++
            } else {
                bindExtrasClassLoader(existing, guestClassLoader)
            }
        }
        return count
    }

    private fun bindExtrasClassLoader(intent: Intent, guestClassLoader: ClassLoader?) {
        if (guestClassLoader == null) return
        runCatching { intent.setExtrasClassLoader(guestClassLoader) }
    }

    private fun preserveReferrerIfNeeded(original: Intent, unwrapped: Intent): Intent {
        if (original.javaClass.name != REFERRER_INTENT_CLASS) return unwrapped
        val referrer = readFieldOrNull(original, original.javaClass, "mReferrer") as? String
        return runCatching {
            val ctor = original.javaClass.getConstructor(Intent::class.java, String::class.java)
            ctor.newInstance(unwrapped, referrer) as Intent
        }.getOrElse { unwrapped }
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
}
