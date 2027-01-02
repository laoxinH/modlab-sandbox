package com.modlab.sandbox.engine.sandbox.stub

import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor

/**
 * Runtime dispatcher forwarding `StubContentProvider$P0..P15` calls to real guest [ContentProvider]s.
 */
interface StubContentProviderDispatcher {
    fun query(
        slotIndex: Int,
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor?

    fun queryWithArgs(
        slotIndex: Int,
        uri: Uri,
        projection: Array<out String>?,
        queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?,
    ): Cursor?

    fun getType(slotIndex: Int, uri: Uri): String?

    fun insert(slotIndex: Int, uri: Uri, values: ContentValues?): Uri?

    fun bulkInsert(slotIndex: Int, uri: Uri, values: Array<out ContentValues>): Int

    fun update(
        slotIndex: Int,
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int

    fun delete(slotIndex: Int, uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int

    fun call(slotIndex: Int, authority: String, method: String, arg: String?, extras: Bundle?): Bundle?

    fun openFile(slotIndex: Int, uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor?

    fun openAssetFile(slotIndex: Int, uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor?

    fun openTypedAssetFile(
        slotIndex: Int,
        uri: Uri,
        mimeTypeFilter: String,
        opts: Bundle?,
        signal: CancellationSignal?,
    ): AssetFileDescriptor? = openAssetFile(slotIndex, uri, "r", signal)

    fun getStreamTypes(slotIndex: Int, uri: Uri, mimeTypeFilter: String): Array<String>? = null

    fun applyBatch(
        slotIndex: Int,
        authority: String,
        operations: ArrayList<ContentProviderOperation>,
    ): Array<ContentProviderResult>
}

@Suppress("TooManyFunctions")
open class StubContentProvider : ContentProvider() {
    open val slotIndex: Int = StubActivity.UNASSIGNED_SLOT

    override fun onCreate(): Boolean {
        StubRuntimeHooks.lifecycleHook?.onStubComponentCreated(KIND_PROVIDER, slotIndex, this)
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = StubRuntimeHooks.awaitProviderDispatcher()?.query(
        slotIndex = slotIndex,
        uri = uri,
        projection = projection,
        selection = selection,
        selectionArgs = selectionArgs,
        sortOrder = sortOrder,
    )

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?,
    ): Cursor? = StubRuntimeHooks.awaitProviderDispatcher()?.queryWithArgs(
        slotIndex = slotIndex,
        uri = uri,
        projection = projection,
        queryArgs = queryArgs,
        cancellationSignal = cancellationSignal,
    )

    override fun getType(uri: Uri): String? = StubRuntimeHooks.awaitProviderDispatcher()?.getType(slotIndex, uri)

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        StubRuntimeHooks.awaitProviderDispatcher()?.insert(slotIndex, uri, values)

    override fun bulkInsert(uri: Uri, values: Array<out ContentValues>): Int =
        StubRuntimeHooks.awaitProviderDispatcher()?.bulkInsert(slotIndex, uri, values) ?: 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        StubRuntimeHooks.awaitProviderDispatcher()?.delete(slotIndex, uri, selection, selectionArgs) ?: 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        StubRuntimeHooks.awaitProviderDispatcher()?.update(slotIndex, uri, values, selection, selectionArgs) ?: 0

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
        StubRuntimeHooks.awaitProviderDispatcher()?.call(slotIndex, "", method, arg, extras)

    override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle? =
        StubRuntimeHooks.awaitProviderDispatcher()?.call(slotIndex, authority, method, arg, extras)

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
        StubRuntimeHooks.awaitProviderDispatcher()?.openFile(slotIndex, uri, mode, null)

    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor? =
        StubRuntimeHooks.awaitProviderDispatcher()?.openFile(slotIndex, uri, mode, signal)

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? =
        StubRuntimeHooks.awaitProviderDispatcher()?.openAssetFile(slotIndex, uri, mode, null)

    override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor? =
        StubRuntimeHooks.awaitProviderDispatcher()?.openAssetFile(slotIndex, uri, mode, signal)

    override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? =
        StubRuntimeHooks.awaitProviderDispatcher()?.openTypedAssetFile(slotIndex, uri, mimeTypeFilter, opts, null)

    override fun openTypedAssetFile(
        uri: Uri,
        mimeTypeFilter: String,
        opts: Bundle?,
        signal: CancellationSignal?,
    ): AssetFileDescriptor? =
        StubRuntimeHooks.awaitProviderDispatcher()?.openTypedAssetFile(slotIndex, uri, mimeTypeFilter, opts, signal)

    override fun getStreamTypes(uri: Uri, mimeTypeFilter: String): Array<String>? =
        StubRuntimeHooks.awaitProviderDispatcher()?.getStreamTypes(slotIndex, uri, mimeTypeFilter)

    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> =
        StubRuntimeHooks.awaitProviderDispatcher()?.applyBatch(slotIndex, "", operations) ?: emptyArray()

    override fun applyBatch(
        authority: String,
        operations: ArrayList<ContentProviderOperation>,
    ): Array<ContentProviderResult> =
        StubRuntimeHooks.awaitProviderDispatcher()?.applyBatch(slotIndex, authority, operations) ?: emptyArray()

    class P0 : StubContentProvider() {
        override val slotIndex: Int = 0
    }

    class P1 : StubContentProvider() {
        override val slotIndex: Int = 1
    }

    class P2 : StubContentProvider() {
        override val slotIndex: Int = 2
    }

    class P3 : StubContentProvider() {
        override val slotIndex: Int = 3
    }

    class P4 : StubContentProvider() {
        override val slotIndex: Int = 4
    }

    class P5 : StubContentProvider() {
        override val slotIndex: Int = 5
    }

    class P6 : StubContentProvider() {
        override val slotIndex: Int = 6
    }

    class P7 : StubContentProvider() {
        override val slotIndex: Int = 7
    }

    class P8 : StubContentProvider() {
        override val slotIndex: Int = 8
    }

    class P9 : StubContentProvider() {
        override val slotIndex: Int = 9
    }

    class P10 : StubContentProvider() {
        override val slotIndex: Int = 10
    }

    class P11 : StubContentProvider() {
        override val slotIndex: Int = 11
    }

    class P12 : StubContentProvider() {
        override val slotIndex: Int = 12
    }

    class P13 : StubContentProvider() {
        override val slotIndex: Int = 13
    }

    class P14 : StubContentProvider() {
        override val slotIndex: Int = 14
    }

    class P15 : StubContentProvider() {
        override val slotIndex: Int = 15
    }

    companion object {
        private const val KIND_PROVIDER = "provider"
    }
}
