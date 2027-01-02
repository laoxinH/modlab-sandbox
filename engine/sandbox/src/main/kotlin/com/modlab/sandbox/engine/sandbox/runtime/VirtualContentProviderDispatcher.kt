package com.modlab.sandbox.engine.sandbox.runtime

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
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapReport
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.process.GuestPrewarmContract
import com.modlab.sandbox.engine.sandbox.process.PrewarmOutcome
import com.modlab.sandbox.engine.sandbox.process.PrewarmOutcomeStatus
import com.modlab.sandbox.engine.sandbox.process.StubProviderUriCodec
import com.modlab.sandbox.engine.sandbox.stub.StubContentProviderDispatcher
import java.util.concurrent.ConcurrentHashMap

/**
 * In-process dispatcher backing `StubContentProvider$P0..P15` inside `:p0`..`:p15` guest slots.
 *
 * Ensures the target guest slot is bootstrapped on cold start, decodes incoming lossless stub URIs
 * and packed `call()` authorities via [StubProviderUriCodec], resolves the target guest
 * [ContentProvider], and forwards CRUD + `call` + `openFile` + `openAssetFile` + `applyBatch`.
 */
class VirtualContentProviderDispatcher(
    private val componentResolver: VirtualComponentResolver,
    private val ensureBootstrappedForProvider: (slotIndex: Int) -> AppResult<GuestBootstrapReport>,
    private val prewarmGuestSlot: ((slotIndex: Int, packageName: String, userId: Int) -> PrewarmOutcome)? = null,
    private val providerLookup: GuestProviderLookup = ActivityThreadProviderLookup(),
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
    private val callingIdentity: GuestProviderCallingIdentity = GuestProviderCallingIdentity(reflector),
    private val externalAccessGuard: ExternalProviderAccessGuard = ExternalProviderAccessGuard(),
    private val logger: ModLabLogger = NoOpModLabLogger,
) : StubContentProviderDispatcher {
    private val providersByAuthority = ConcurrentHashMap<String, ContentProvider>()

    fun registerProvider(authority: String, provider: ContentProvider) {
        if (authority.isNotBlank()) {
            providersByAuthority[authority] = provider
        }
    }

    override fun query(
        slotIndex: Int,
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return null
        return provider.query(guestUri, projection, selection, selectionArgs, sortOrder)
    }

    override fun queryWithArgs(
        slotIndex: Int,
        uri: Uri,
        projection: Array<out String>?,
        queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?,
    ): Cursor? {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return null
        return provider.query(guestUri, projection, queryArgs, cancellationSignal)
    }

    override fun getType(slotIndex: Int, uri: Uri): String? {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return null
        return provider.getType(guestUri)
    }

    override fun insert(slotIndex: Int, uri: Uri, values: ContentValues?): Uri? {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return null
        return provider.insert(guestUri, values)
    }

    override fun bulkInsert(slotIndex: Int, uri: Uri, values: Array<out ContentValues>): Int {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return 0
        return provider.bulkInsert(guestUri, values)
    }

    override fun update(
        slotIndex: Int,
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return 0
        return provider.update(guestUri, values, selection, selectionArgs)
    }

    override fun delete(slotIndex: Int, uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return 0
        return provider.delete(guestUri, selection, selectionArgs)
    }

    override fun call(slotIndex: Int, authority: String, method: String, arg: String?, extras: Bundle?): Bundle? {
        externalAccessGuard.assertCallAllowed(method)
        return if (method == GuestPrewarmContract.METHOD_PREWARM_GUEST) {
            handlePrewarmCall(slotIndex, extras)
        } else {
            val unpacked = StubProviderUriCodec.unpackCallMetadata(extras)
            val rawAuthority = unpacked.targetAuthority ?: authority.takeIf { it.isNotBlank() }
            val guestAuthority = rawAuthority?.let(StubProviderUriCodec::stripUserIdPrefix)
            val isBareStub = guestAuthority != null &&
                com.modlab.sandbox.engine.sandbox.process.StubComponentNames.parseSlotIndexFromAuthority(
                    guestAuthority,
                ) != null
            val provider = if (guestAuthority != null && !isBareStub) {
                resolveProvider(slotIndex, guestAuthority)
            } else {
                if (isBareStub) {
                    logger.w(
                        TAG,
                        "Ignoring StubContentProvider.call() missing unpacked guest authority",
                        mapOf("slot" to slotIndex.toString(), "method" to method),
                    )
                }
                null
            }
            if (guestAuthority != null && provider != null) {
                callingIdentity.withCallingIdentity(provider, unpacked.callingPackage) {
                    provider.call(guestAuthority, method, arg, unpacked.cleanExtras)
                }
            } else {
                null
            }
        }
    }

    private fun handlePrewarmCall(slotIndex: Int, extras: Bundle?): Bundle {
        val targetPackage = extras?.getString(GuestPrewarmContract.KEY_PACKAGE_NAME).orEmpty()
        val userId = extras?.getInt(GuestPrewarmContract.KEY_USER_ID, VirtualApp.DEFAULT_USER_ID)
            ?: VirtualApp.DEFAULT_USER_ID
        val handler = prewarmGuestSlot
            ?: return Bundle().apply {
                putBoolean(GuestPrewarmContract.KEY_OK, false)
                putString(GuestPrewarmContract.KEY_ERROR_CODE, GuestPrewarmContract.CODE_PREWARM_FAILED)
                putString(GuestPrewarmContract.KEY_ERROR_MESSAGE, "Prewarm handler unavailable in slot P$slotIndex")
            }
        val outcome = handler(slotIndex, targetPackage, userId)
        return Bundle().apply {
            putBoolean(GuestPrewarmContract.KEY_OK, outcome.isReady)
            putBoolean(
                GuestPrewarmContract.KEY_ALREADY_READY,
                outcome.status == PrewarmOutcomeStatus.ALREADY_READY,
            )
            putLong(GuestPrewarmContract.KEY_ELAPSED_MS, outcome.elapsedMs)
            outcome.error?.let { err ->
                putString(GuestPrewarmContract.KEY_ERROR_CODE, err.code)
                putString(GuestPrewarmContract.KEY_ERROR_MESSAGE, err.message)
            }
        }
    }

    override fun openFile(slotIndex: Int, uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor? {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return null
        return if (signal != null) {
            provider.openFile(guestUri, mode, signal)
        } else {
            provider.openFile(guestUri, mode)
        }
    }

    override fun openAssetFile(
        slotIndex: Int,
        uri: Uri,
        mode: String,
        signal: CancellationSignal?,
    ): AssetFileDescriptor? {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return null
        return if (signal != null) {
            provider.openAssetFile(guestUri, mode, signal)
        } else {
            provider.openAssetFile(guestUri, mode)
        }
    }

    override fun openTypedAssetFile(
        slotIndex: Int,
        uri: Uri,
        mimeTypeFilter: String,
        opts: Bundle?,
        signal: CancellationSignal?,
    ): AssetFileDescriptor? {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return null
        return if (signal != null) {
            provider.openTypedAssetFile(guestUri, mimeTypeFilter, opts, signal)
        } else {
            provider.openTypedAssetFile(guestUri, mimeTypeFilter, opts)
        }
    }

    override fun getStreamTypes(slotIndex: Int, uri: Uri, mimeTypeFilter: String): Array<String>? {
        val (provider, guestUri) = resolveForUri(slotIndex, uri) ?: return null
        return provider.getStreamTypes(guestUri, mimeTypeFilter)
    }

    override fun applyBatch(
        slotIndex: Int,
        authority: String,
        operations: ArrayList<ContentProviderOperation>,
    ): Array<ContentProviderResult> {
        externalAccessGuard.assertBatchAllowed()
        var resolvedAuthority: String? = null
        for (operation in operations) {
            val decoded = StubProviderUriCodec.decodeStubUri(operation.uri)
            if (decoded != null) {
                if (resolvedAuthority == null) resolvedAuthority = decoded.guestAuthority
                rewriteOperationUri(operation, decoded.guestUri)
            }
        }
        val targetAuthority = resolvedAuthority ?: authority
        val provider = resolveProvider(slotIndex, targetAuthority) ?: return emptyArray()
        return provider.applyBatch(targetAuthority, operations)
    }

    private fun resolveForUri(slotIndex: Int, uri: Uri): Pair<ContentProvider, Uri>? {
        val decoded = StubProviderUriCodec.decodeStubUri(uri)
        val rawAuthority = decoded?.guestAuthority ?: uri.authority?.takeIf { it.isNotBlank() } ?: return null
        val guestAuthority = StubProviderUriCodec.stripUserIdPrefix(rawAuthority)
        if (externalAccessGuard.isExternalCaller()) {
            val report = (ensureBootstrappedForProvider(slotIndex) as? AppResult.Success)?.data
            val userId = report?.userId ?: VirtualApp.DEFAULT_USER_ID
            val component = componentResolver.resolveProviderByAuthority(guestAuthority, userId)
            externalAccessGuard.assertUriAccessAllowed(decoded, guestAuthority, component)
        }
        val baseGuestUri = decoded?.guestUri ?: uri
        val guestUri = if (guestAuthority != rawAuthority) {
            baseGuestUri.buildUpon().authority(guestAuthority).build()
        } else {
            baseGuestUri
        }
        val provider = resolveProvider(slotIndex, guestAuthority) ?: return null
        return provider to guestUri
    }

    private fun resolveProvider(slotIndex: Int, guestAuthority: String): ContentProvider? {
        val report = (ensureBootstrappedForProvider(slotIndex) as? AppResult.Success)?.data
        val existing = providersByAuthority[guestAuthority]
            ?: providerLookup.findInstalledProvider(guestAuthority)?.also { installed ->
                providersByAuthority.putIfAbsent(guestAuthority, installed)
            }
        if (existing != null) return providersByAuthority[guestAuthority] ?: existing

        if (report == null) {
            logger.w(
                TAG,
                "Guest slot bootstrap unavailable while resolving ContentProvider",
                mapOf("slot" to slotIndex.toString(), "authority" to guestAuthority),
            )
            return null
        }

        val component = componentResolver.resolveProviderByAuthority(guestAuthority, report.userId)
        val created = component?.let { providerLookup.instantiateAndAttach(guestAuthority, it, report) }
        if (component != null && created != null) {
            component.authorities.forEach { auth -> providersByAuthority.putIfAbsent(auth, created) }
        }
        return providersByAuthority[guestAuthority] ?: created
    }

    private fun rewriteOperationUri(operation: ContentProviderOperation, guestUri: Uri) {
        val field = (reflector.findField(ContentProviderOperation::class.java, "mUri") as? AppResult.Success)?.data
            ?: return
        reflector.setFieldValue(field, operation, guestUri)
    }

    companion object {
        private const val TAG = "VirtualCpDispatcher"
    }
}
