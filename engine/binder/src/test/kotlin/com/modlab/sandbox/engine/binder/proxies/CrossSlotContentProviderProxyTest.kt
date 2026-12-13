package com.modlab.sandbox.engine.binder.proxies

import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderProxyDelegates
import com.modlab.sandbox.engine.binder.BinderProxyRegistry
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class CrossSlotContentProviderProxyTest {
    private val context = BinderContext(
        hostPackageName = HOST_PKG,
        guestPackageName = GUEST_PKG,
        userId = 0,
        hostUid = 10123,
        authorityMappings = mapOf(REMOTE_AUTHORITY to "legacy.should.not.clobber"),
    )

    private class FakeProviderHolder(@JvmField var provider: Any?, @JvmField var connection: IBinder? = null)

    private interface FakeColdStartActivityManager {
        fun getContentProvider(
            callerProcess: String,
            callingPkg: String,
            authority: String,
            userId: Int,
            stable: Boolean,
        ): FakeProviderHolder

        fun removeContentProvider(connection: IBinder, stable: Boolean)
    }

    private class ColdStartRecordingAms(private val holders: List<FakeProviderHolder>) : FakeColdStartActivityManager {
        var getContentProviderCalls = 0
        val seenAuthorities = mutableListOf<String>()
        val removedConnections = mutableListOf<Pair<IBinder, Boolean>>()

        override fun getContentProvider(
            callerProcess: String,
            callingPkg: String,
            authority: String,
            userId: Int,
            stable: Boolean,
        ): FakeProviderHolder {
            seenAuthorities.add(authority)
            val index = getContentProviderCalls.coerceAtMost(holders.lastIndex)
            getContentProviderCalls++
            return holders[index]
        }

        override fun removeContentProvider(connection: IBinder, stable: Boolean) {
            removedConnections.add(connection to stable)
        }
    }

    private interface FakeMultiArgActivityManager {
        fun getContentProvider(
            callerProcess: String,
            callingPkg: String,
            authority: String,
            userId: Int,
        ): FakeProviderHolder

        fun getContentProviderExternal(authority: String, userId: Int, token: IBinder, tag: String): FakeProviderHolder
    }

    private interface FakeCrossSlotProvider {
        fun asBinder(): IBinder

        fun query(callingPkg: String, uri: Uri, selection: String): String

        fun insert(callingPkg: String, uri: Uri): Uri

        fun bulkInsert(callingPkg: String, uris: Array<Uri>): Int

        fun call(callingPkg: String, authority: String, method: String, arg: String?, extras: Bundle?): String
    }

    private class RecordingProvider(private val insertReturnUri: Uri? = null) : FakeCrossSlotProvider {
        val binder: IBinder = mockk()
        var lastQueryUri: Uri? = null
        var lastInsertUri: Uri? = null
        var lastBatchUris: Array<Uri>? = null
        val callRecords = mutableListOf<String>()

        override fun asBinder(): IBinder = binder

        override fun query(callingPkg: String, uri: Uri, selection: String): String {
            lastQueryUri = uri
            return "queried:$callingPkg"
        }

        override fun insert(callingPkg: String, uri: Uri): Uri {
            lastInsertUri = uri
            return insertReturnUri ?: uri
        }

        override fun bulkInsert(callingPkg: String, uris: Array<Uri>): Int {
            lastBatchUris = uris
            return uris.size
        }

        override fun call(
            callingPkg: String,
            authority: String,
            method: String,
            arg: String?,
            extras: Bundle?,
        ): String {
            val record = "$callingPkg|$authority|$method|$arg"
            callRecords.add(record)
            return record
        }
    }

    private class RecordingAms(private val rawProvider: Any) : FakeMultiArgActivityManager {
        var lastCallerProcess: String? = null
        var lastCallingPkg: String? = null
        var lastAuthority: String? = null
        var lastExternalAuthority: String? = null

        override fun getContentProvider(
            callerProcess: String,
            callingPkg: String,
            authority: String,
            userId: Int,
        ): FakeProviderHolder {
            lastCallerProcess = callerProcess
            lastCallingPkg = callingPkg
            lastAuthority = authority
            return FakeProviderHolder(rawProvider)
        }

        override fun getContentProviderExternal(
            authority: String,
            userId: Int,
            token: IBinder,
            tag: String,
        ): FakeProviderHolder {
            lastExternalAuthority = authority
            return FakeProviderHolder(rawProvider)
        }
    }

    @Test
    fun `ActivityManagerProxy rewrites guest authority and forwards targetGuestAuthority`() {
        val rawProvider = RecordingProvider()
        val amsTarget = RecordingAms(rawProvider)
        val seenAuthorities = mutableListOf<String>()
        val seenCallAuthorities = mutableListOf<String?>()

        val resolutionDelegate = ContentProviderResolutionDelegate { candidate ->
            seenAuthorities.add(candidate)
            if (candidate == REMOTE_AUTHORITY) {
                ResolvedStubProvider(REMOTE_AUTHORITY, STUB_AUTHORITY_P1, slotIndex = 1)
            } else {
                null
            }
        }
        val transformer = createAuthorityRewritingTransformer(seenCallAuthorities, STUB_AUTHORITY_P1)
        val cpProxy = ContentProviderProxy(context, uriTransformer = transformer)
        val amProxy = ActivityManagerProxy(
            binderContext = context,
            contentProviderProxy = cpProxy,
            contentProviderResolutionDelegate = resolutionDelegate,
        )
        val ams = (amProxy.createProxyForTarget(amsTarget) as AppResult.Success).data as FakeMultiArgActivityManager

        val holder = ams.getContentProvider("$GUEST_PKG:main", GUEST_PKG, REMOTE_AUTHORITY, 0)
        assertEquals("$GUEST_PKG:main", amsTarget.lastCallerProcess)
        assertEquals(HOST_PKG, amsTarget.lastCallingPkg)
        assertEquals(STUB_AUTHORITY_P1, amsTarget.lastAuthority)
        assertEquals(listOf(REMOTE_AUTHORITY), seenAuthorities)

        val wrapped = holder.provider as FakeCrossSlotProvider
        assertNotSame(rawProvider, wrapped)
        assertEquals(
            "$HOST_PKG|$STUB_AUTHORITY_P1|ping|v1",
            wrapped.call(GUEST_PKG, REMOTE_AUTHORITY, "ping", "v1", null),
        )
        assertEquals(listOf<String?>(REMOTE_AUTHORITY), seenCallAuthorities)

        val externalHolder = ams.getContentProviderExternal("media", 0, mockk(), "tag")
        assertEquals("media", amsTarget.lastExternalAuthority)
        val externalWrapped = externalHolder.provider as FakeCrossSlotProvider
        assertEquals("$HOST_PKG|media|info|null", externalWrapped.call(GUEST_PKG, "media", "info", null, null))
        assertEquals(listOf<String?>(REMOTE_AUTHORITY, null), seenCallAuthorities)
    }

    @Test
    fun `ContentProviderProxy encodes incoming URIs rewrites call args and decodes insert return URI`() {
        val guestUri = mockk<Uri>(name = "guestUri")
        val encodedUri = mockk<Uri>(name = "encodedUri")
        val batchA = mockk<Uri>(name = "batchA")
        val encodedBatchA = mockk<Uri>(name = "encodedBatchA")
        val batchB = mockk<Uri>(name = "batchB")
        val encodedBatchB = mockk<Uri>(name = "encodedBatchB")
        val returnedStubUri = mockk<Uri>(name = "returnedStubUri")
        val decodedGuestUri = mockk<Uri>(name = "decodedGuestUri")

        val sharedStubProvider = RecordingProvider(insertReturnUri = returnedStubUri)
        val transformer = createCodecTransformer(
            encodeMap = mapOf(guestUri to encodedUri, batchA to encodedBatchA, batchB to encodedBatchB),
            decodeMap = mapOf(returnedStubUri to decodedGuestUri),
        )

        val cpProxy = ContentProviderProxy(context, uriTransformer = transformer)
        val wrappedA = (
            cpProxy.wrap(
                sharedStubProvider,
                targetGuestAuthority = "com.guest.auth.a",
            ) as AppResult.Success
            )
            .data as FakeCrossSlotProvider
        val wrappedB = (
            cpProxy.wrap(
                sharedStubProvider,
                targetGuestAuthority = "com.guest.auth.b",
            ) as AppResult.Success
            )
            .data as FakeCrossSlotProvider

        assertEquals("queried:$HOST_PKG", wrappedA.query(GUEST_PKG, guestUri, "id=1"))
        assertSame(encodedUri, sharedStubProvider.lastQueryUri)

        assertSame(decodedGuestUri, wrappedA.insert(GUEST_PKG, guestUri))
        assertSame(encodedUri, sharedStubProvider.lastInsertUri)

        assertEquals(2, wrappedA.bulkInsert(GUEST_PKG, arrayOf(batchA, batchB)))
        assertSame(encodedBatchA, sharedStubProvider.lastBatchUris!![0])
        assertSame(encodedBatchB, sharedStubProvider.lastBatchUris!![1])

        assertEquals(
            "$HOST_PKG|$STUB_AUTHORITY_P1#com.guest.auth.a|echo|1",
            wrappedA.call(GUEST_PKG, "com.guest.auth.a", "echo", "1", null),
        )
        assertEquals(
            "$HOST_PKG|$STUB_AUTHORITY_P1#com.guest.auth.b|echo|2",
            wrappedB.call(GUEST_PKG, "com.guest.auth.b", "echo", "2", null),
        )
        assertEquals(2, sharedStubProvider.callRecords.size)
    }

    @Test
    fun `BinderProxyRegistry createDefault wires cross-slot ContentProvider delegates`() {
        val guestUri = mockk<Uri>(name = "regGuestUri")
        val encodedUri = mockk<Uri>(name = "regEncodedUri")
        val returnedStubUri = mockk<Uri>(name = "regStubUri")
        val decodedUri = mockk<Uri>(name = "regDecodedUri")
        val rawProvider = RecordingProvider(insertReturnUri = returnedStubUri)
        val amsTarget = RecordingAms(rawProvider)

        val delegates = BinderProxyDelegates(
            contentProviderResolutionDelegate = ContentProviderResolutionDelegate { auth ->
                if (auth == REMOTE_AUTHORITY) ResolvedStubProvider(auth, STUB_AUTHORITY_P1, slotIndex = 1) else null
            },
            contentProviderUriTransformer = createCodecTransformer(
                encodeMap = mapOf(guestUri to encodedUri),
                decodeMap = mapOf(returnedStubUri to decodedUri),
            ),
        )
        val registry = BinderProxyRegistry.createDefault(context, delegates = delegates)
        val amProxy = registry.getTypedProxy(ActivityManagerProxy.SERVICE_NAME, ActivityManagerProxy::class.java)!!
        val ams = (amProxy.createProxyForTarget(amsTarget) as AppResult.Success).data as FakeMultiArgActivityManager

        val holder = ams.getContentProvider("$HOST_PKG:p0", GUEST_PKG, REMOTE_AUTHORITY, 0)
        assertEquals(STUB_AUTHORITY_P1, amsTarget.lastAuthority)
        val wrapped = holder.provider as FakeCrossSlotProvider
        assertSame(decodedUri, wrapped.insert(GUEST_PKG, guestUri))
        assertSame(encodedUri, rawProvider.lastInsertUri)
        assertNull(delegates.activityServiceIntentDelegate)
    }

    @Test
    fun `getContentProvider retries cold-start null provider cleans up connections and wraps when published`() {
        val conn1 = mockk<IBinder>(name = "conn1")
        val conn2 = mockk<IBinder>(name = "conn2")
        val conn3 = mockk<IBinder>(name = "conn3")
        val realProvider = RecordingProvider()
        val amsTarget = ColdStartRecordingAms(
            holders = listOf(
                FakeProviderHolder(provider = null, connection = conn1),
                FakeProviderHolder(provider = null, connection = conn2),
                FakeProviderHolder(provider = realProvider, connection = conn3),
            ),
        )
        val sleptMs = mutableListOf<Long>()
        val seenCallAuthorities = mutableListOf<String?>()
        val cpProxy = ContentProviderProxy(
            context,
            uriTransformer = createAuthorityRewritingTransformer(seenCallAuthorities, STUB_AUTHORITY_P1),
        )
        val amProxy = ActivityManagerProxy(
            binderContext = context,
            contentProviderProxy = cpProxy,
            contentProviderResolutionDelegate = ContentProviderResolutionDelegate { auth ->
                if (auth == REMOTE_AUTHORITY) ResolvedStubProvider(auth, STUB_AUTHORITY_P1, slotIndex = 1) else null
            },
            coldStartConfig = ContentProviderColdStartConfig(
                sleepMs = { ms -> sleptMs.add(ms) },
            ),
        )
        val ams = (amProxy.createProxyForTarget(amsTarget) as AppResult.Success).data as FakeColdStartActivityManager

        val holder = ams.getContentProvider("$HOST_PKG:p0", GUEST_PKG, REMOTE_AUTHORITY, 0, true)

        assertEquals(3, amsTarget.getContentProviderCalls)
        assertEquals(listOf(STUB_AUTHORITY_P1, STUB_AUTHORITY_P1, STUB_AUTHORITY_P1), amsTarget.seenAuthorities)
        assertEquals(listOf(conn1 to true, conn2 to true), amsTarget.removedConnections)
        assertEquals(listOf(25L, 25L), sleptMs)
        assertSame(conn3, holder.connection)
        assertEquals(0L, amProxy.snapshot().errorCount)

        val wrapped = holder.provider as FakeCrossSlotProvider
        assertNotSame(realProvider, wrapped)
        assertEquals(
            "$HOST_PKG|$STUB_AUTHORITY_P1|ping|v1",
            wrapped.call(GUEST_PKG, REMOTE_AUTHORITY, "ping", "v1", null),
        )
        assertEquals(listOf<String?>(REMOTE_AUTHORITY), seenCallAuthorities)
    }

    @Test
    fun `getContentProvider stops cleanly on cold-start timeout exhaustion and skips unresolved authorities`() {
        val pendingConnections = List(5) { idx -> mockk<IBinder>(name = "timeoutConn$idx") }
        val amsTarget = ColdStartRecordingAms(
            holders = pendingConnections.map { conn -> FakeProviderHolder(provider = null, connection = conn) },
        )
        var fakeNowMs = 0L
        val sleptMs = mutableListOf<Long>()
        val amProxy = ActivityManagerProxy(
            binderContext = context,
            contentProviderProxy = ContentProviderProxy(context),
            contentProviderResolutionDelegate = ContentProviderResolutionDelegate { auth ->
                if (auth == REMOTE_AUTHORITY) ResolvedStubProvider(auth, STUB_AUTHORITY_P1, slotIndex = 1) else null
            },
            coldStartConfig = ContentProviderColdStartConfig(
                pollIntervalMs = 25L,
                maxWaitMs = 100L,
                maxRetryAttempts = 10,
                sleepMs = { ms ->
                    fakeNowMs += ms
                    sleptMs.add(ms)
                },
                clockMs = { fakeNowMs },
            ),
        )
        val ams = (amProxy.createProxyForTarget(amsTarget) as AppResult.Success).data as FakeColdStartActivityManager

        val timedOutHolder = ams.getContentProvider("$HOST_PKG:p0", GUEST_PKG, REMOTE_AUTHORITY, 0, false)

        assertNull(timedOutHolder.provider)
        assertEquals(5, amsTarget.getContentProviderCalls)
        assertEquals(pendingConnections.take(4).map { it to false }, amsTarget.removedConnections)
        assertEquals(listOf(25L, 25L, 25L, 25L), sleptMs)
        assertEquals(1L, amProxy.snapshot().errorCount)
        assertEquals(BinderErrorCodes.PROVIDER_COLD_START_TIMEOUT, amProxy.snapshot().lastError?.code)

        // Unresolved system provider must not trigger cold-start retries.
        val systemHolder = ams.getContentProvider("$HOST_PKG:p0", GUEST_PKG, "media", 0, true)
        assertNull(systemHolder.provider)
        assertEquals(6, amsTarget.getContentProviderCalls)
        assertEquals(4, amsTarget.removedConnections.size)
        assertEquals(4, sleptMs.size)
        assertEquals(1L, amProxy.snapshot().errorCount)
    }

    @Test
    fun `local in-process ContentProviderHolder with null provider and null connection skips cold-start polling`() {
        val localHolder = FakeProviderHolder(provider = null, connection = null)
        val amsTarget = ColdStartRecordingAms(listOf(localHolder))
        val sleptMs = mutableListOf<Long>()
        val amProxy = ActivityManagerProxy(
            binderContext = context,
            contentProviderResolutionDelegate = ContentProviderResolutionDelegate { authority ->
                if (authority == REMOTE_AUTHORITY) {
                    ResolvedStubProvider(REMOTE_AUTHORITY, "com.modlab.sandbox.stub.provider.p0", slotIndex = 0)
                } else {
                    null
                }
            },
            coldStartConfig = ContentProviderColdStartConfig(
                pollIntervalMs = 25L,
                maxWaitMs = 5_000L,
                sleepMs = { sleptMs.add(it) },
            ),
        )
        val ams = (amProxy.createProxyForTarget(amsTarget) as AppResult.Success).data as FakeColdStartActivityManager

        val resultHolder = ams.getContentProvider("$HOST_PKG:p0", GUEST_PKG, REMOTE_AUTHORITY, 0, true)

        assertSame(localHolder, resultHolder)
        assertEquals(1, amsTarget.getContentProviderCalls)
        assertEquals(emptyList<Long>(), sleptMs)
        assertEquals(0L, amProxy.snapshot().errorCount)
    }

    private fun createAuthorityRewritingTransformer(
        seenAuthorities: MutableList<String?>,
        stubAuthority: String,
    ): ContentProviderUriTransformer = object : ContentProviderUriTransformer {
        override fun encodeGuestUri(uri: Uri): Uri = uri

        override fun decodeStubUri(uri: Uri): Uri = uri

        override fun rewriteCallArguments(
            methodName: String,
            args: Array<Any?>,
            targetGuestAuthority: String?,
        ): Array<Any?> {
            seenAuthorities.add(targetGuestAuthority)
            return args.copyOf().also { updated ->
                for (i in updated.indices) {
                    if (targetGuestAuthority != null && updated[i] == targetGuestAuthority) {
                        updated[i] = stubAuthority
                    }
                }
            }
        }
    }

    private fun createCodecTransformer(
        encodeMap: Map<Uri, Uri>,
        decodeMap: Map<Uri, Uri>,
    ): ContentProviderUriTransformer = object : ContentProviderUriTransformer {
        override fun encodeGuestUri(uri: Uri): Uri = encodeMap[uri] ?: uri

        override fun decodeStubUri(uri: Uri): Uri = decodeMap[uri] ?: uri

        override fun rewriteCallArguments(
            methodName: String,
            args: Array<Any?>,
            targetGuestAuthority: String?,
        ): Array<Any?> = args.copyOf().also { copy ->
            for (i in copy.indices) {
                if (targetGuestAuthority != null && copy[i] == targetGuestAuthority) {
                    copy[i] = "$STUB_AUTHORITY_P1#$targetGuestAuthority"
                }
            }
        }
    }

    companion object {
        private const val HOST_PKG = "com.modlab.sandbox"
        private const val GUEST_PKG = "com.example.guest"
        private const val REMOTE_AUTHORITY = "com.example.guest.remote.cp"
        private const val STUB_AUTHORITY_P1 = "com.modlab.sandbox.stub.provider.p1"
    }
}
