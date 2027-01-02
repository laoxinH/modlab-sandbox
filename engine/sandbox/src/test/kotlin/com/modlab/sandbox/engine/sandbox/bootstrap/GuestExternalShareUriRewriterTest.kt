package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class GuestExternalShareUriRewriterTest {
    private data class FakeIntentState(
        val action: String? = null,
        val data: Uri? = null,
        val type: String? = null,
        val clipData: ClipData? = null,
        val singleUris: Map<String, Uri> = emptyMap(),
        val uriLists: Map<String, List<Uri>> = emptyMap(),
        val nestedIntent: Intent? = null,
        val nestedArrays: Map<String, List<Intent?>> = emptyMap(),
    )

    private class FakeIntentAdapter(private val states: MutableMap<Intent, FakeIntentState>) :
        GuestExternalShareUriRewriter.ExternalIntentUriAdapter {
        val capturedTypes = mutableMapOf<Intent, String?>()
        val capturedData = mutableMapOf<Intent, Uri?>()
        val capturedSingleUris = mutableMapOf<Intent, Map<String, Uri>>()
        val capturedUriLists = mutableMapOf<Intent, Map<String, ArrayList<Uri>>>()
        val capturedNested = mutableMapOf<Intent, Intent?>()
        val capturedNestedArrays = mutableMapOf<Intent, Map<String, Array<Intent?>>>()

        override fun readAction(intent: Intent): String? = states[intent]?.action

        override fun readData(intent: Intent): Uri? = states[intent]?.data

        override fun readType(intent: Intent): String? = states[intent]?.type

        override fun readClipData(intent: Intent): ClipData? = states[intent]?.clipData

        override fun readSingleUriExtra(intent: Intent, key: String): Uri? = states[intent]?.singleUris?.get(key)

        override fun readUriListExtra(intent: Intent, key: String): List<Uri>? = states[intent]?.uriLists?.get(key)

        override fun readNestedIntent(intent: Intent, key: String): Intent? = states[intent]?.nestedIntent

        override fun readNestedIntentArray(intent: Intent, key: String): List<Intent?>? =
            states[intent]?.nestedArrays?.get(key)

        override fun cloneAndApply(
            intent: Intent,
            newData: Uri?,
            newType: String?,
            newClipData: ClipData?,
            rewrittenSingleUris: Map<String, Uri>,
            rewrittenUriLists: Map<String, ArrayList<Uri>>,
            rewrittenNestedIntent: Intent?,
            rewrittenNestedArrays: Map<String, Array<Intent?>>,
        ): Intent {
            val clone = mockk<Intent>(relaxed = true)
            capturedData[clone] = newData
            capturedTypes[clone] = newType
            capturedSingleUris[clone] = rewrittenSingleUris
            capturedUriLists[clone] = rewrittenUriLists
            capturedNested[clone] = rewrittenNestedIntent
            capturedNestedArrays[clone] = rewrittenNestedArrays
            return clone
        }

        override fun rewriteClipData(
            clipData: ClipData,
            encodeUri: (Uri) -> Uri?,
            rewriteNested: (Intent) -> Intent?,
        ): ClipData? = null
    }

    @Test
    fun `rewrites ACTION_CHOOSER nested EXTRA_INTENT stream and preserves MIME type on data URI`() {
        val virtualUri = mockUri("content://com.guest.fp/doc.txt")
        val stubUri = mockUri("content://com.modlab.sandbox.sandbox.stub.p0/com.guest.fp/doc.txt")
        val sendIntent = mockk<Intent>(relaxed = true)
        val altIntent = mockk<Intent>(relaxed = true)
        val chooserIntent = mockk<Intent>(relaxed = true)
        val adapter = FakeIntentAdapter(
            mutableMapOf(
                sendIntent to FakeIntentState(
                    action = Intent.ACTION_SEND,
                    data = virtualUri,
                    type = "text/plain",
                    singleUris = mapOf(Intent.EXTRA_STREAM to virtualUri),
                ),
                altIntent to FakeIntentState(
                    action = Intent.ACTION_SEND,
                    singleUris = mapOf(MediaStore.EXTRA_OUTPUT to virtualUri),
                ),
                chooserIntent to FakeIntentState(
                    action = Intent.ACTION_CHOOSER,
                    nestedIntent = sendIntent,
                    nestedArrays = mapOf(Intent.EXTRA_INITIAL_INTENTS to listOf(altIntent)),
                ),
            ),
        )

        val rewritten = GuestExternalShareUriRewriter.rewriteExternalIntentUris(
            intent = chooserIntent,
            encodeVirtualUri = { uri -> if (uri === virtualUri) stubUri else null },
            adapter = adapter,
        )

        assertNotNull(rewritten)
        val nestedClone = adapter.capturedNested[rewritten]
        assertNotNull(nestedClone)
        assertSame(stubUri, adapter.capturedData[nestedClone])
        assertEquals("text/plain", adapter.capturedTypes[nestedClone])
        assertSame(stubUri, adapter.capturedSingleUris[nestedClone]?.get(Intent.EXTRA_STREAM))
        val altClone = adapter.capturedNestedArrays[rewritten]?.get(Intent.EXTRA_INITIAL_INTENTS)?.single()
        assertSame(stubUri, adapter.capturedSingleUris[altClone]?.get(MediaStore.EXTRA_OUTPUT))
    }

    @Test
    fun `rewrites ACTION_SEND_MULTIPLE uri list and returns null when no virtual URI exists`() {
        val virtualUri = mockUri("content://com.guest.fp/a.png")
        val systemUri = mockUri("content://media/external/images/1")
        val stubUri = mockUri("content://com.modlab.sandbox.sandbox.stub.p1/com.guest.fp/a.png")
        val multiIntent = mockk<Intent>(relaxed = true)
        val plainIntent = mockk<Intent>(relaxed = true)
        val adapter = FakeIntentAdapter(
            mutableMapOf(
                multiIntent to FakeIntentState(
                    action = Intent.ACTION_SEND_MULTIPLE,
                    uriLists = mapOf(Intent.EXTRA_STREAM to listOf(virtualUri, systemUri)),
                ),
                plainIntent to FakeIntentState(
                    action = Intent.ACTION_VIEW,
                    data = systemUri,
                ),
            ),
        )

        val rewritten = GuestExternalShareUriRewriter.rewriteExternalIntentUris(
            intent = multiIntent,
            encodeVirtualUri = { uri -> if (uri === virtualUri) stubUri else null },
            adapter = adapter,
        )
        assertNotNull(rewritten)
        assertEquals(listOf(stubUri, systemUri), adapter.capturedUriLists[rewritten]?.get(Intent.EXTRA_STREAM))

        val untouched = GuestExternalShareUriRewriter.rewriteExternalIntentUris(
            intent = plainIntent,
            encodeVirtualUri = { uri -> if (uri === virtualUri) stubUri else null },
            adapter = adapter,
        )
        assertNull(untouched)
    }

    private fun mockUri(text: String): Uri = mockk(relaxed = true) {
        every { scheme } returns "content"
        every { this@mockk.toString() } returns text
    }
}
