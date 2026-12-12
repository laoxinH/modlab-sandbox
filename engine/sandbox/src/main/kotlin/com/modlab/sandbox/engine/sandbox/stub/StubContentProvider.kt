package com.modlab.sandbox.engine.sandbox.stub

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri

open class StubContentProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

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

    class P0 : StubContentProvider()
    class P1 : StubContentProvider()
    class P2 : StubContentProvider()
    class P3 : StubContentProvider()
    class P4 : StubContentProvider()
    class P5 : StubContentProvider()
    class P6 : StubContentProvider()
    class P7 : StubContentProvider()
    class P8 : StubContentProvider()
    class P9 : StubContentProvider()
    class P10 : StubContentProvider()
    class P11 : StubContentProvider()
    class P12 : StubContentProvider()
    class P13 : StubContentProvider()
    class P14 : StubContentProvider()
    class P15 : StubContentProvider()
}
