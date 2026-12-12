package com.modlab.sandbox.engine.sandbox.stub

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri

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
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0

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
