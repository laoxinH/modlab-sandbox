package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import android.net.Uri

/**
 * Helpers for rewriting guest `content://` URIs in URI-grant IPC arguments and stripping
 * URI grant flags as a last-resort anti-crash fallback during external `startActivity` retries.
 */
object UriPermissionGrantHelper {
    const val ALL_URI_GRANT_FLAGS: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    private const val DEFAULT_MAX_DEPTH = 4
    private val NESTED_INTENT_ARRAY_EXTRAS = listOf(
        Intent.EXTRA_INITIAL_INTENTS,
        Intent.EXTRA_ALTERNATE_INTENTS,
    )
    private val URI_SECURITY_KEYWORDS = listOf(
        "uri",
        "grant",
        "provider",
        "content://",
        "permission denial: reading",
        "permission denial: writing",
    )

    interface GrantFlagStripAdapter {
        fun stripGrantFlagsFromIntent(intent: Intent, maxDepth: Int = DEFAULT_MAX_DEPTH): Intent?
    }

    object AndroidGrantFlagStripAdapter : GrantFlagStripAdapter {
        override fun stripGrantFlagsFromIntent(intent: Intent, maxDepth: Int): Intent? {
            if (maxDepth <= 0) return null
            val currentFlags = intent.flags
            val clearedFlags = currentFlags and ALL_URI_GRANT_FLAGS.inv()
            var changed = clearedFlags != currentFlags
            val clone = Intent(intent).apply {
                if (clearedFlags != currentFlags) {
                    flags = clearedFlags
                }
            }
            if (stripNestedSingleIntent(clone, maxDepth - 1)) {
                changed = true
            }
            for (extraKey in NESTED_INTENT_ARRAY_EXTRAS) {
                if (stripNestedIntentArray(clone, extraKey, maxDepth - 1)) {
                    changed = true
                }
            }
            return if (changed) clone else null
        }

        private fun stripNestedSingleIntent(clone: Intent, nextDepth: Int): Boolean {
            val nested = runCatching {
                clone.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            }.getOrNull() ?: return false
            val stripped = stripGrantFlagsFromIntent(nested, nextDepth) ?: return false
            clone.putExtra(Intent.EXTRA_INTENT, stripped)
            return true
        }

        private fun stripNestedIntentArray(clone: Intent, extraKey: String, nextDepth: Int): Boolean {
            val rawArray = runCatching {
                clone.getParcelableArrayExtra(extraKey, Intent::class.java)
            }.getOrNull() ?: return false
            var changed = false
            val updated = Array(rawArray.size) { index ->
                val item = rawArray[index]
                val stripped = item?.let { stripGrantFlagsFromIntent(it, nextDepth) }
                if (stripped != null) {
                    changed = true
                    stripped
                } else {
                    item
                }
            }
            if (changed) {
                clone.putExtra(extraKey, updated)
            }
            return changed
        }
    }

    fun rewriteUriArgs(args: Array<Any?>, encoder: (Uri) -> Uri): Boolean {
        var changed = false
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Uri -> {
                    val encoded = encoder(arg)
                    if (encoded !== arg) {
                        args[index] = encoded
                        changed = true
                    }
                }

                is Array<*> -> if (rewriteUriArray(arg, encoder)) {
                    changed = true
                }

                is List<*> -> {
                    val updatedList = rewriteUriList(arg, encoder)
                    if (updatedList != null) {
                        args[index] = updatedList
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun rewriteUriArray(array: Array<*>, encoder: (Uri) -> Uri): Boolean {
        if (!array.isArrayOf<Uri>()) return false
        @Suppress("UNCHECKED_CAST")
        val uris = array as Array<Uri?>
        var changed = false
        for (index in uris.indices) {
            val uri = uris[index] ?: continue
            val encoded = encoder(uri)
            if (encoded !== uri) {
                uris[index] = encoded
                changed = true
            }
        }
        return changed
    }

    private fun rewriteUriList(list: List<*>, encoder: (Uri) -> Uri): List<Any?>? {
        if (list.isEmpty() || list.none { it is Uri }) return null
        var changed = false
        val copy = ArrayList<Any?>(list.size)
        for (item in list) {
            if (item is Uri) {
                val encoded = encoder(item)
                if (encoded !== item) {
                    changed = true
                }
                copy.add(encoded)
            } else {
                copy.add(item)
            }
        }
        return if (changed) copy else null
    }

    fun isLikelyUriGrantSecurityException(ex: SecurityException): Boolean {
        val message = ex.message?.lowercase().orEmpty()
        return URI_SECURITY_KEYWORDS.any { message.contains(it) }
    }

    fun stripGrantFlagsInArgs(
        args: Array<Any?>,
        adapter: GrantFlagStripAdapter = AndroidGrantFlagStripAdapter,
    ): Boolean {
        var changed = false
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Intent -> {
                    val stripped = adapter.stripGrantFlagsFromIntent(arg)
                    if (stripped != null) {
                        args[index] = stripped
                        changed = true
                    }
                }

                is Array<*> -> if (stripGrantFlagsInIntentArray(arg, adapter)) {
                    changed = true
                }
            }
        }
        return changed
    }

    private fun stripGrantFlagsInIntentArray(array: Array<*>, adapter: GrantFlagStripAdapter): Boolean {
        if (!array.isArrayOf<Intent>()) return false
        @Suppress("UNCHECKED_CAST")
        val intents = array as Array<Intent?>
        var changed = false
        for (index in intents.indices) {
            val item = intents[index] ?: continue
            val stripped = adapter.stripGrantFlagsFromIntent(item)
            if (stripped != null) {
                intents[index] = stripped
                changed = true
            }
        }
        return changed
    }
}
