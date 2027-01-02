package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore

/**
 * Recursively rewrites virtual guest `content://` URIs inside outgoing external [Intent]s
 * (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`, `ACTION_CHOOSER`, `ACTION_VIEW`, etc.) to the owning
 * process slot's `StubContentProvider$PN` URI so Android's `UriGrantsManagerService` can grant
 * temporary read/write access on behalf of the host sandbox UID.
 */
internal object GuestExternalShareUriRewriter {
    private const val DEFAULT_MAX_DEPTH = 4
    private val NESTED_INTENT_ARRAY_EXTRAS = listOf(
        Intent.EXTRA_INITIAL_INTENTS,
        Intent.EXTRA_ALTERNATE_INTENTS,
    )

    interface ExternalIntentUriAdapter {
        fun readAction(intent: Intent): String?

        fun readData(intent: Intent): Uri?

        fun readType(intent: Intent): String?

        fun readClipData(intent: Intent): ClipData?

        fun readSingleUriExtra(intent: Intent, key: String): Uri?

        fun readUriListExtra(intent: Intent, key: String): List<Uri>?

        fun readNestedIntent(intent: Intent, key: String): Intent?

        fun readNestedIntentArray(intent: Intent, key: String): List<Intent?>?

        fun cloneAndApply(
            intent: Intent,
            newData: Uri?,
            newType: String?,
            newClipData: ClipData?,
            rewrittenSingleUris: Map<String, Uri>,
            rewrittenUriLists: Map<String, ArrayList<Uri>>,
            rewrittenNestedIntent: Intent?,
            rewrittenNestedArrays: Map<String, Array<Intent?>>,
        ): Intent

        fun rewriteClipData(
            clipData: ClipData,
            encodeUri: (Uri) -> Uri?,
            rewriteNested: (Intent) -> Intent?,
        ): ClipData?
    }

    object AndroidExternalIntentUriAdapter : ExternalIntentUriAdapter {
        override fun readAction(intent: Intent): String? = intent.action

        override fun readData(intent: Intent): Uri? = intent.data

        override fun readType(intent: Intent): String? = intent.type

        override fun readClipData(intent: Intent): ClipData? = intent.clipData

        override fun readSingleUriExtra(intent: Intent, key: String): Uri? =
            runCatching { intent.getParcelableExtra(key, Uri::class.java) }.getOrNull()

        override fun readUriListExtra(intent: Intent, key: String): List<Uri>? =
            runCatching { intent.getParcelableArrayListExtra(key, Uri::class.java) }.getOrNull()

        override fun readNestedIntent(intent: Intent, key: String): Intent? =
            runCatching { intent.getParcelableExtra(key, Intent::class.java) }.getOrNull()

        override fun readNestedIntentArray(intent: Intent, key: String): List<Intent?>? =
            runCatching { intent.getParcelableArrayExtra(key, Intent::class.java)?.toList() }.getOrNull()

        @Suppress("LongParameterList")
        override fun cloneAndApply(
            intent: Intent,
            newData: Uri?,
            newType: String?,
            newClipData: ClipData?,
            rewrittenSingleUris: Map<String, Uri>,
            rewrittenUriLists: Map<String, ArrayList<Uri>>,
            rewrittenNestedIntent: Intent?,
            rewrittenNestedArrays: Map<String, Array<Intent?>>,
        ): Intent = Intent(intent).apply {
            if (newData != null) {
                setDataAndType(newData, newType)
            }
            if (newClipData != null) {
                clipData = newClipData
            }
            rewrittenSingleUris.forEach { (key, uri) -> putExtra(key, uri) }
            rewrittenUriLists.forEach { (key, list) -> putParcelableArrayListExtra(key, list) }
            if (rewrittenNestedIntent != null) {
                putExtra(Intent.EXTRA_INTENT, rewrittenNestedIntent)
            }
            rewrittenNestedArrays.forEach { (key, array) -> putExtra(key, array) }
        }

        override fun rewriteClipData(
            clipData: ClipData,
            encodeUri: (Uri) -> Uri?,
            rewriteNested: (Intent) -> Intent?,
        ): ClipData? {
            if (clipData.itemCount <= 0) return null
            var changed = false
            val items = ArrayList<ClipData.Item>(clipData.itemCount)
            for (index in 0 until clipData.itemCount) {
                val item = clipData.getItemAt(index)
                val newUri = item.uri?.let(encodeUri)
                val newIntent = item.intent?.let(rewriteNested)
                if (newUri != null || newIntent != null) {
                    changed = true
                    items.add(
                        ClipData.Item(
                            item.text,
                            item.htmlText,
                            newIntent ?: item.intent,
                            newUri ?: item.uri,
                        ),
                    )
                } else {
                    items.add(item)
                }
            }
            if (!changed) return null
            val rebuilt = ClipData(clipData.description, items.first())
            for (index in 1 until items.size) {
                rebuilt.addItem(items[index])
            }
            return rebuilt
        }
    }

    fun rewriteExternalIntentUris(
        intent: Intent,
        encodeVirtualUri: (Uri) -> Uri?,
        adapter: ExternalIntentUriAdapter = AndroidExternalIntentUriAdapter,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): Intent? {
        if (maxDepth <= 0) return null
        val encode: (Uri) -> Uri? = { uri ->
            encodeVirtualUri(uri)?.takeIf { encoded -> encoded != uri }
        }
        val rewriteNested: (Intent) -> Intent? = { nested ->
            rewriteExternalIntentUris(nested, encodeVirtualUri, adapter, maxDepth - 1)
        }
        val newData = adapter.readData(intent)?.let(encode)
        val newClipData = adapter.readClipData(intent)?.let { adapter.rewriteClipData(it, encode, rewriteNested) }
        val singleUris = linkedMapOf<String, Uri>()
        val uriLists = linkedMapOf<String, ArrayList<Uri>>()
        collectStreamExtras(intent, adapter, encode, singleUris, uriLists)
        adapter.readSingleUriExtra(intent, MediaStore.EXTRA_OUTPUT)?.let(encode)?.let {
            singleUris[MediaStore.EXTRA_OUTPUT] = it
        }
        val nestedIntent = adapter.readNestedIntent(intent, Intent.EXTRA_INTENT)?.let(rewriteNested)
        val nestedArrays = collectNestedIntentArrays(intent, adapter, rewriteNested)
        val anyChanged = newData != null ||
            newClipData != null ||
            singleUris.isNotEmpty() ||
            uriLists.isNotEmpty() ||
            nestedIntent != null ||
            nestedArrays.isNotEmpty()
        return if (!anyChanged) {
            null
        } else {
            adapter.cloneAndApply(
                intent = intent,
                newData = newData,
                newType = adapter.readType(intent),
                newClipData = newClipData,
                rewrittenSingleUris = singleUris,
                rewrittenUriLists = uriLists,
                rewrittenNestedIntent = nestedIntent,
                rewrittenNestedArrays = nestedArrays,
            )
        }
    }

    private fun collectStreamExtras(
        intent: Intent,
        adapter: ExternalIntentUriAdapter,
        encode: (Uri) -> Uri?,
        singleOut: MutableMap<String, Uri>,
        listOut: MutableMap<String, ArrayList<Uri>>,
    ) {
        val preferList = adapter.readAction(intent) == Intent.ACTION_SEND_MULTIPLE
        if (preferList) {
            if (!tryCollectUriList(intent, Intent.EXTRA_STREAM, adapter, encode, listOut)) {
                adapter.readSingleUriExtra(intent, Intent.EXTRA_STREAM)?.let(encode)?.let {
                    singleOut[Intent.EXTRA_STREAM] = it
                }
            }
        } else {
            val single = adapter.readSingleUriExtra(intent, Intent.EXTRA_STREAM)
            if (single != null) {
                encode(single)?.let { singleOut[Intent.EXTRA_STREAM] = it }
            } else {
                tryCollectUriList(intent, Intent.EXTRA_STREAM, adapter, encode, listOut)
            }
        }
    }

    private fun tryCollectUriList(
        intent: Intent,
        key: String,
        adapter: ExternalIntentUriAdapter,
        encode: (Uri) -> Uri?,
        listOut: MutableMap<String, ArrayList<Uri>>,
    ): Boolean {
        val rawList = adapter.readUriListExtra(intent, key) ?: return false
        var changed = false
        val rebuilt = ArrayList<Uri>(rawList.size)
        for (uri in rawList) {
            val encoded = encode(uri)
            if (encoded != null) {
                changed = true
                rebuilt.add(encoded)
            } else {
                rebuilt.add(uri)
            }
        }
        if (changed) {
            listOut[key] = rebuilt
        }
        return true
    }

    private fun collectNestedIntentArrays(
        intent: Intent,
        adapter: ExternalIntentUriAdapter,
        rewriteNested: (Intent) -> Intent?,
    ): Map<String, Array<Intent?>> {
        val result = linkedMapOf<String, Array<Intent?>>()
        for (key in NESTED_INTENT_ARRAY_EXTRAS) {
            val items = adapter.readNestedIntentArray(intent, key) ?: continue
            var changed = false
            val rebuilt = Array(items.size) { index ->
                val item = items[index]
                val rewritten = item?.let(rewriteNested)
                if (rewritten != null) {
                    changed = true
                    rewritten
                } else {
                    item
                }
            }
            if (changed) {
                result[key] = rebuilt
            }
        }
        return result
    }
}
