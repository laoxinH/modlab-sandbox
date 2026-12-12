package com.modlab.sandbox.engine.sandbox.process

import android.net.Uri
import android.os.Bundle
import java.io.ByteArrayOutputStream

data class DecodedStubProviderUri(val guestAuthority: String, val guestUriString: String, val stubSlotIndex: Int)

data class DecodedAndroidStubUri(val guestAuthority: String, val guestUri: Uri, val stubSlotIndex: Int)

/**
 * Pure, lossless URI & `call()` authority codec for cross-slot `StubContentProvider$P0..P15` forwarding.
 *
 * Encodes any guest URI `content://<guestAuth>/<path>?<query>#<fragment>` into
 * `content://<stubAuth>/<percentEncodedGuestAuth>/<path>?<query>#<fragment>`, supporting arbitrary
 * multiple authorities hosted inside the same process slot without 1-to-1 map collisions.
 */
object StubProviderUriCodec {
    const val EXTRA_CP_TARGET_AUTHORITY = "com.modlab.sandbox.extra.CP_TARGET_AUTHORITY"
    private const val CONTENT_SCHEME_PREFIX = "content://"
    private const val HEX_RADIX = 16
    private const val BYTE_MASK = 0xFF
    private const val HEX_DIGITS = "0123456789ABCDEF"

    fun encodeGuestUriString(stubAuthority: String, guestUriString: String): String {
        if (stubAuthority.isBlank() || !guestUriString.startsWith(CONTENT_SCHEME_PREFIX, ignoreCase = true)) {
            return guestUriString
        }
        val withoutScheme = guestUriString.substring(CONTENT_SCHEME_PREFIX.length)
        val authorityEnd = findAuthorityEnd(withoutScheme)
        val guestAuthority = withoutScheme.substring(0, authorityEnd)
        val alreadyStub = guestAuthority == stubAuthority ||
            StubComponentNames.parseSlotIndexFromAuthority(guestAuthority) != null
        if (guestAuthority.isBlank() || alreadyStub) {
            return guestUriString
        }
        val tail = withoutScheme.substring(authorityEnd)
        val encodedAuth = percentEncodeSegment(guestAuthority)
        return "$CONTENT_SCHEME_PREFIX$stubAuthority/$encodedAuth$tail"
    }

    fun decodeStubUriString(stubUriString: String): DecodedStubProviderUri? {
        if (!stubUriString.startsWith(CONTENT_SCHEME_PREFIX, ignoreCase = true)) return null
        val withoutScheme = stubUriString.substring(CONTENT_SCHEME_PREFIX.length)
        val authorityEnd = findAuthorityEnd(withoutScheme)
        val stubAuthority = withoutScheme.substring(0, authorityEnd)
        val slotIndex = StubComponentNames.parseSlotIndexFromAuthority(stubAuthority)
        val tail = withoutScheme.substring(authorityEnd)
        if (slotIndex == null || !tail.startsWith('/')) return null

        val afterLeadingSlash = tail.substring(1)
        val segmentEnd = findAuthorityEnd(afterLeadingSlash)
        val guestAuthority = percentDecodeSegment(afterLeadingSlash.substring(0, segmentEnd))
        val remaining = afterLeadingSlash.substring(segmentEnd)
        return if (guestAuthority.isBlank()) {
            null
        } else {
            DecodedStubProviderUri(
                guestAuthority = guestAuthority,
                guestUriString = "$CONTENT_SCHEME_PREFIX$guestAuthority$remaining",
                stubSlotIndex = slotIndex,
            )
        }
    }

    fun unwrapStubUriStringOrSelf(uriString: String): String =
        decodeStubUriString(uriString)?.guestUriString ?: uriString

    fun encodeGuestUri(stubAuthority: String, guestUri: Uri): Uri {
        val raw = guestUri.toString()
        val encoded = encodeGuestUriString(stubAuthority, raw)
        return if (encoded == raw) guestUri else Uri.parse(encoded)
    }

    fun decodeStubUri(stubUri: Uri): DecodedAndroidStubUri? {
        val decoded = decodeStubUriString(stubUri.toString()) ?: return null
        return DecodedAndroidStubUri(
            guestAuthority = decoded.guestAuthority,
            guestUri = Uri.parse(decoded.guestUriString),
            stubSlotIndex = decoded.stubSlotIndex,
        )
    }

    fun decodeStubUriOrSelf(uri: Uri): Uri = decodeStubUri(uri)?.guestUri ?: uri

    fun packCallAuthorityMap(extras: Map<String, Any?>?, targetGuestAuthority: String): Map<String, Any?> {
        val copy = LinkedHashMap<String, Any?>((extras?.size ?: 0) + 1)
        if (extras != null) {
            copy.putAll(extras)
        }
        copy[EXTRA_CP_TARGET_AUTHORITY] = targetGuestAuthority
        return copy
    }

    fun unpackCallAuthorityMap(extras: Map<String, Any?>?): Pair<String?, Map<String, Any?>?> {
        if (extras == null || !extras.containsKey(EXTRA_CP_TARGET_AUTHORITY)) {
            return null to extras
        }
        val targetAuthority = extras[EXTRA_CP_TARGET_AUTHORITY] as? String
        val cleaned = LinkedHashMap<String, Any?>(extras.size)
        for ((key, value) in extras) {
            if (key != EXTRA_CP_TARGET_AUTHORITY) {
                cleaned[key] = value
            }
        }
        return targetAuthority?.takeIf { it.isNotBlank() } to cleaned
    }

    fun packCallExtras(extras: Bundle?, targetGuestAuthority: String): Bundle {
        val copy = if (extras != null) Bundle(extras) else Bundle()
        copy.putString(EXTRA_CP_TARGET_AUTHORITY, targetGuestAuthority)
        return copy
    }

    fun unpackCallAuthority(extras: Bundle?): Pair<String?, Bundle?> {
        if (extras == null || !extras.containsKey(EXTRA_CP_TARGET_AUTHORITY)) {
            return null to extras
        }
        val targetAuthority = extras.getString(EXTRA_CP_TARGET_AUTHORITY)?.takeIf { it.isNotBlank() }
        val cleaned = Bundle(extras)
        cleaned.remove(EXTRA_CP_TARGET_AUTHORITY)
        return targetAuthority to cleaned
    }

    fun rewriteProviderCallArguments(
        methodName: String,
        args: Array<Any?>,
        targetGuestAuthority: String,
        stubAuthority: String,
    ): Array<Any?> {
        val updated = args.copyOf()
        var bundleIdx = -1
        for (index in updated.indices) {
            val arg = updated[index]
            if (arg is String && arg == targetGuestAuthority) {
                updated[index] = stubAuthority
            } else if (arg is Bundle) {
                bundleIdx = index
            }
        }
        if (methodName == "call") {
            if (bundleIdx >= 0) {
                updated[bundleIdx] = packCallExtras(updated[bundleIdx] as? Bundle, targetGuestAuthority)
            } else if (updated.isNotEmpty() && updated.last() == null) {
                updated[updated.lastIndex] = packCallExtras(null, targetGuestAuthority)
            }
        }
        return updated
    }

    internal fun percentEncodeSegment(segment: String): String {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (rawByte in bytes) {
            val code = rawByte.toInt() and BYTE_MASK
            if (isUnreservedChar(code)) {
                out.append(code.toChar())
            } else {
                out.append('%')
                out.append(HEX_DIGITS[(code ushr 4) and 0x0F])
                out.append(HEX_DIGITS[code and 0x0F])
            }
        }
        return out.toString()
    }

    internal fun percentDecodeSegment(encoded: String): String {
        if ('%' !in encoded) return encoded
        val out = ByteArrayOutputStream(encoded.length)
        var idx = 0
        while (idx < encoded.length) {
            val ch = encoded[idx]
            if (ch == '%' && idx + 2 < encoded.length) {
                val hi = Character.digit(encoded[idx + 1], HEX_RADIX)
                val lo = Character.digit(encoded[idx + 2], HEX_RADIX)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    idx += 3
                    continue
                }
            }
            out.write(ch.toString().toByteArray(Charsets.UTF_8))
            idx++
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun findAuthorityEnd(value: String): Int {
        for (i in value.indices) {
            val c = value[i]
            if (c == '/' || c == '?' || c == '#') return i
        }
        return value.length
    }

    private fun isUnreservedChar(code: Int): Boolean = (code in 'A'.code..'Z'.code) ||
        (code in 'a'.code..'z'.code) ||
        (code in '0'.code..'9'.code) ||
        code == '-'.code ||
        code == '.'.code ||
        code == '_'.code ||
        code == '~'.code
}
