package com.modlab.sample.guest

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.util.Log

/**
 * Multi-process probe [ContentProvider] declared in `:remote` to verify cross-slot process
 * allocation (`:p0` <-> `:p1`) and lossless `StubContentProvider` forwarding on Android 15–17.
 */
class RemoteProbeProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        Log.i(TAG, "RemoteProbeProvider.onCreate pid=${Process.myPid()} proc=${currentProcessName()}")
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = call(AUTHORITY, method, arg, extras)

    override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD_PING) return null
        val pid = Process.myPid()
        val proc = currentProcessName()
        Log.i(TAG, "RemoteProbeProvider.call(ping) authority=$authority pid=$pid proc=$proc")
        return Bundle().apply {
            putString(KEY_STATUS, STATUS_OK)
            putInt(KEY_PID, pid)
            putString(KEY_PROCESS_NAME, proc)
            putString(KEY_AUTHORITY, authority)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(arrayOf(KEY_STATUS, KEY_PID, KEY_PROCESS_NAME)).apply {
        addRow(arrayOf<Any>(STATUS_OK, Process.myPid(), currentProcessName()))
    }

    override fun getType(uri: Uri): String = MIME_TYPE

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0

    private fun currentProcessName(): String = runCatching { Application.getProcessName() }.getOrDefault("unknown")

    companion object {
        private const val TAG = "ModLabGuestDemo"
        const val AUTHORITY = "com.modlab.sample.guest.remoteprobe"
        const val CONTENT_URI_STRING = "content://$AUTHORITY"
        const val METHOD_PING = "ping"
        const val STATUS_OK = "REMOTE_CP_OK"
        const val KEY_STATUS = "status"
        const val KEY_PID = "pid"
        const val KEY_PROCESS_NAME = "process_name"
        const val KEY_AUTHORITY = "authority"
        private const val MIME_TYPE = "vnd.android.cursor.item/vnd.modlab.remoteprobe"
    }
}
