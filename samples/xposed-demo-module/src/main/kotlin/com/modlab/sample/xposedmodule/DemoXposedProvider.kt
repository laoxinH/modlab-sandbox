package com.modlab.sample.xposedmodule

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.service.IXposedService

/**
 * Standard `libxposed-service` API 102 handshake `ContentProvider`.
 *
 * Receives the framework's [IXposedService] binder via `call("SendBinder", null, extras)` and
 * attaches it to [DemoXposedServiceClient].
 */
class DemoXposedProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == IXposedService.SEND_BINDER) {
            val binder = extras?.getBinder(KEY_BINDER)
            val service = binder?.let { IXposedService.Stub.asInterface(it) }
            DemoXposedServiceClient.attachService(service)
            Log.i(TAG, "Received IXposedService binder connected=${service != null}")
            return Bundle()
        }
        return super.call(method, arg, extras)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0

    companion object {
        private const val TAG = "ModLabXposedDemo"
        private const val KEY_BINDER = "binder"
    }
}
