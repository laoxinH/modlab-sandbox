package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderReflection

/**
 * Inspects Android 15-17 `ClientTransaction` items for `ActivityResultItem` entries and restores
 * legacy storage permission names/results rewritten by [LegacyStoragePermissionBridge].
 *
 * Uses a lock-free fast path ([LegacyStoragePermissionBridge.hasPendingRequests]) so normal
 * transactions incur zero reflection overhead.
 */
class PermissionResultTransactionRewriter(private val bridge: LegacyStoragePermissionBridge) {
    fun rewriteTransaction(clientTransaction: Any): Int {
        if (!bridge.hasPendingRequests()) return 0
        val items = readTransactionItems(clientTransaction) ?: return 0
        var rewrittenCount = 0
        for (item in items) {
            if (item != null && item.javaClass.name == ACTIVITY_RESULT_ITEM_CLASS) {
                val results = readResultInfoList(item) ?: continue
                rewrittenCount += rewriteResultInfos(results)
            }
        }
        return rewrittenCount
    }

    internal fun rewriteResultInfos(resultInfos: List<*>): Int {
        if (!bridge.hasPendingRequests()) return 0
        var count = 0
        for (entry in resultInfos) {
            if (entry != null && rewriteSingleResultInfo(entry)) {
                count++
            }
        }
        return count
    }

    private fun rewriteSingleResultInfo(entry: Any): Boolean {
        val clazz = entry.javaClass
        val requestCode = readFieldOrNull(entry, clazz, "mRequestCode") as? Int ?: return false
        val resultWho = readFieldOrNull(entry, clazz, "mResultWho") as? String
        val data = readFieldOrNull(entry, clazz, "mData") as? Intent
        return bridge.restorePermissionResult(requestCode, resultWho, data)
    }

    private fun readResultInfoList(activityResultItem: Any): List<*>? {
        val itemClass = activityResultItem.javaClass
        val list = readFieldOrNull(activityResultItem, itemClass, "mResultInfoList") as? List<*>
        return list ?: readFieldOrNull(activityResultItem, itemClass, "mResults") as? List<*>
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

    companion object {
        private const val ACTIVITY_RESULT_ITEM_CLASS = "android.app.servertransaction.ActivityResultItem"
    }
}
