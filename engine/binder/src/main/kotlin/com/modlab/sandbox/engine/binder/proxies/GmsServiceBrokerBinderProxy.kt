package com.modlab.sandbox.engine.binder.proxies

import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import com.modlab.sandbox.core.error.EngineError
import java.io.FileDescriptor

/**
 * Lightweight [IBinder] proxy for external `IGmsServiceBroker` services bound by virtual guests.
 *
 * When host Google Play Services rejects `IGmsServiceBroker.getService` (code `46`) with a
 * cross-UID `SecurityException` (`Unknown calling package name '<guest>'`), this proxy:
 * 1. Rewrites `GetServiceRequest`'s SafeParcelable `callingPackage` field (field ID `4`) from
 *    `guestPackageName` to `hostPackageName` via Binder-safe `Parcel.appendFrom` and retries.
 * 2. If host GMS still rejects the host identity (e.g., API key / SHA-1 mismatch), converts the
 *    synchronous `SecurityException` into a standard `IGmsCallbacks.onPostInitComplete(SERVICE_INVALID)`
 *    callback so Firebase / GMS SDKs degrade cleanly instead of crashing the guest main thread.
 */
class GmsServiceBrokerBinderProxy(
    private val delegate: IBinder,
    private val hostPackageName: String,
    private val guestPackageName: String,
    private val onDiagnostic: (EngineError.Binder) -> Unit = {},
    private val parcelOps: GmsBrokerParcelOps = AndroidGmsBrokerParcelOps,
) : IBinder {
    override fun getInterfaceDescriptor(): String? = delegate.interfaceDescriptor

    override fun pingBinder(): Boolean = delegate.pingBinder()

    override fun isBinderAlive(): Boolean = delegate.isBinderAlive()

    override fun queryLocalInterface(descriptor: String): IInterface? = null

    override fun dump(fd: FileDescriptor, args: Array<out String>?) = delegate.dump(fd, args)

    override fun dumpAsync(fd: FileDescriptor, args: Array<out String>?) = delegate.dumpAsync(fd, args)

    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) = delegate.linkToDeath(recipient, flags)

    override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean =
        delegate.unlinkToDeath(recipient, flags)

    override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        val result = delegate.transact(code, data, reply, flags)
        val shouldInspect = code == TRANSACTION_GET_SERVICE && reply != null && guestPackageName != hostPackageName
        val securityError = if (shouldInspect) parcelOps.peekSecurityException(requireNotNull(reply)) else null
        return if (securityError != null && isCallingPackageMismatch(securityError, guestPackageName)) {
            recoverFromCallingPackageMismatch(code, data, requireNotNull(reply), flags, securityError)
        } else {
            result
        }
    }

    private fun recoverFromCallingPackageMismatch(
        code: Int,
        data: Parcel,
        reply: Parcel,
        flags: Int,
        originalError: SecurityException,
    ): Boolean {
        val rewritten = parcelOps.rewriteCallingPackage(data, guestPackageName, hostPackageName)
        if (rewritten != null) {
            val retryOutcome = retryWithRewrittenParcel(code, rewritten, reply, flags)
            if (retryOutcome != null) {
                emitDiagnostic(
                    code = CODE_GMS_CALLING_PKG_REWRITTEN,
                    message = "Rewrote GMS GetServiceRequest callingPackage $guestPackageName -> $hostPackageName",
                    cause = null,
                )
                return retryOutcome
            }
        }
        val callbackBinder = rewritten?.callbackBinder ?: parcelOps.extractCallbackBinder(data)
        parcelOps.clearReplyToNoException(reply)
        if (callbackBinder != null) {
            parcelOps.dispatchServiceInvalid(callbackBinder)
        }
        emitDiagnostic(
            code = CODE_GMS_DEGRADED_SERVICE_INVALID,
            message = "Degraded GMS SecurityException for $guestPackageName to SERVICE_INVALID callback",
            cause = originalError,
        )
        return true
    }

    private fun retryWithRewrittenParcel(
        code: Int,
        rewritten: RewrittenGmsRequest,
        targetReply: Parcel,
        flags: Int,
    ): Boolean? {
        val retryReply = parcelOps.obtainReply()
        return try {
            val ok = delegate.transact(code, rewritten.patchedData, retryReply, flags)
            if (parcelOps.peekSecurityException(retryReply) == null) {
                parcelOps.copyReply(retryReply, targetReply)
                ok
            } else {
                null
            }
        } catch (_: SecurityException) {
            null
        } finally {
            parcelOps.recycle(retryReply)
            parcelOps.recycle(rewritten.patchedData)
        }
    }

    private fun emitDiagnostic(code: String, message: String, cause: Throwable?) {
        onDiagnostic(
            EngineError.Binder(
                serviceName = SERVICE_NAME,
                methodName = METHOD_GET_SERVICE,
                code = code,
                message = message,
                cause = cause,
            ),
        )
    }

    companion object {
        const val GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker"
        const val GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks"
        const val TRANSACTION_GET_SERVICE = 46
        const val TRANSACTION_ON_POST_INIT_COMPLETE = 1
        const val STATUS_SERVICE_INVALID = 9
        const val SAFE_PARCEL_OBJECT_HEADER = 20293
        const val FIELD_CALLING_PACKAGE = 4
        const val CODE_GMS_CALLING_PKG_REWRITTEN = "ENG_BINDER_GMS_PKG_REWRITTEN"
        const val CODE_GMS_DEGRADED_SERVICE_INVALID = "ENG_BINDER_GMS_DEGRADED"
        private const val SERVICE_NAME = "gms_service_broker"
        private const val METHOD_GET_SERVICE = "getService"

        internal fun isGmsServiceBroker(binder: IBinder): Boolean =
            runCatching { binder.interfaceDescriptor == GMS_BROKER_DESCRIPTOR }.getOrDefault(false)

        internal fun isCallingPackageMismatch(error: SecurityException, guestPackageName: String): Boolean {
            val msg = error.message ?: return false
            return msg.contains("Unknown calling package name", ignoreCase = true) ||
                msg.contains("does not belong to", ignoreCase = true) ||
                msg.contains("Calling package", ignoreCase = true) ||
                (guestPackageName.isNotBlank() && msg.contains(guestPackageName))
        }
    }
}

data class RewrittenGmsRequest(val patchedData: Parcel, val callbackBinder: IBinder?)

/**
 * Abstraction over Android [Parcel] SafeParcelable manipulation so [GmsServiceBrokerBinderProxy]
 * can be verified cleanly on the JVM without Robolectric.
 */
interface GmsBrokerParcelOps {
    fun peekSecurityException(reply: Parcel): SecurityException?

    fun extractCallbackBinder(data: Parcel): IBinder?

    fun rewriteCallingPackage(data: Parcel, guestPackageName: String, hostPackageName: String): RewrittenGmsRequest?

    fun obtainReply(): Parcel

    fun copyReply(source: Parcel, destination: Parcel)

    fun clearReplyToNoException(reply: Parcel)

    fun dispatchServiceInvalid(callbackBinder: IBinder)

    fun recycle(parcel: Parcel)
}

internal object AndroidGmsBrokerParcelOps : GmsBrokerParcelOps {
    private const val EXTENDED_SIZE_MASK = 0xFFFF0000.toInt()
    private const val SHORT_MASK = 0xFFFF

    override fun peekSecurityException(reply: Parcel): SecurityException? {
        val savedPos = reply.dataPosition()
        return try {
            reply.setDataPosition(0)
            reply.readException()
            null
        } catch (se: SecurityException) {
            se
        } catch (_: Throwable) {
            null
        } finally {
            reply.setDataPosition(savedPos)
        }
    }

    override fun extractCallbackBinder(data: Parcel): IBinder? {
        val savedPos = data.dataPosition()
        return try {
            data.setDataPosition(0)
            data.enforceInterface(GmsServiceBrokerBinderProxy.GMS_BROKER_DESCRIPTOR)
            data.readStrongBinder()
        } catch (_: Throwable) {
            null
        } finally {
            data.setDataPosition(savedPos)
        }
    }

    override fun rewriteCallingPackage(
        data: Parcel,
        guestPackageName: String,
        hostPackageName: String,
    ): RewrittenGmsRequest? {
        val savedPos = data.dataPosition()
        return try {
            data.setDataPosition(0)
            rewriteCallingPackageAtZero(data, guestPackageName, hostPackageName)
        } catch (_: Throwable) {
            null
        } finally {
            data.setDataPosition(savedPos)
        }
    }

    private fun rewriteCallingPackageAtZero(
        data: Parcel,
        guestPackageName: String,
        hostPackageName: String,
    ): RewrittenGmsRequest? {
        data.enforceInterface(GmsServiceBrokerBinderProxy.GMS_BROKER_DESCRIPTOR)
        val callbackBinder = data.readStrongBinder()
        val present = data.readInt()
        val objHeaderPos = data.dataPosition()
        val objHeader = if (present == 1) data.readInt() else 0
        val validHeader = present == 1 &&
            (objHeader and SHORT_MASK) == GmsServiceBrokerBinderProxy.SAFE_PARCEL_OBJECT_HEADER
        if (!validHeader) return null
        val objHasExtSize = (objHeader and EXTENDED_SIZE_MASK) == EXTENDED_SIZE_MASK
        val objSize = readSafeParcelSize(data, objHeader)
        val objEnd = data.dataPosition() + objSize
        val fieldSpan = if (objSize > 0 && objEnd <= data.dataSize()) {
            findCallingPackageField(data, objEnd, guestPackageName)
        } else {
            null
        }
        return fieldSpan?.let { span ->
            val patched =
                buildPatchedParcel(data, objHeaderPos, objHeader, objHasExtSize, objSize, span, hostPackageName)
            RewrittenGmsRequest(patchedData = patched, callbackBinder = callbackBinder)
        }
    }

    override fun obtainReply(): Parcel = Parcel.obtain()

    override fun copyReply(source: Parcel, destination: Parcel) {
        destination.setDataPosition(0)
        destination.setDataSize(0)
        destination.appendFrom(source, 0, source.dataSize())
        destination.setDataPosition(0)
    }

    override fun clearReplyToNoException(reply: Parcel) {
        reply.setDataPosition(0)
        reply.setDataSize(0)
        reply.writeNoException()
        reply.setDataPosition(0)
    }

    override fun dispatchServiceInvalid(callbackBinder: IBinder) {
        val cbData = Parcel.obtain()
        val cbReply = Parcel.obtain()
        try {
            cbData.writeInterfaceToken(GmsServiceBrokerBinderProxy.GMS_CALLBACKS_DESCRIPTOR)
            cbData.writeInt(GmsServiceBrokerBinderProxy.STATUS_SERVICE_INVALID)
            cbData.writeStrongBinder(null)
            cbData.writeInt(0)
            callbackBinder.transact(
                GmsServiceBrokerBinderProxy.TRANSACTION_ON_POST_INIT_COMPLETE,
                cbData,
                cbReply,
                IBinder.FLAG_ONEWAY,
            )
        } catch (_: Throwable) {
            // Best-effort callback; main-thread crash has already been prevented.
        } finally {
            cbData.recycle()
            cbReply.recycle()
        }
    }

    override fun recycle(parcel: Parcel) {
        parcel.recycle()
    }

    private data class FieldSpan(val headerPos: Int, val dataEnd: Int)

    private fun findCallingPackageField(data: Parcel, objEnd: Int, expectedPkg: String): FieldSpan? {
        while (data.dataPosition() < objEnd) {
            val fieldHeaderPos = data.dataPosition()
            val fieldHeader = data.readInt()
            val fieldId = fieldHeader and SHORT_MASK
            val fieldSize = readSafeParcelSize(data, fieldHeader)
            val fieldDataStart = data.dataPosition()
            val fieldDataEnd = fieldDataStart + fieldSize
            if (fieldSize < 0 || fieldDataEnd > objEnd) return null
            if (fieldId == GmsServiceBrokerBinderProxy.FIELD_CALLING_PACKAGE) {
                val pkg = data.readString()
                return if (pkg == expectedPkg) FieldSpan(fieldHeaderPos, fieldDataEnd) else null
            }
            data.setDataPosition(fieldDataEnd)
        }
        return null
    }

    private fun buildPatchedParcel(
        source: Parcel,
        objHeaderPos: Int,
        objHeader: Int,
        objHasExtSize: Boolean,
        objSize: Int,
        fieldSpan: FieldSpan,
        hostPackageName: String,
    ): Parcel {
        val patched = Parcel.obtain()
        patched.appendFrom(source, 0, fieldSpan.headerPos)
        patched.writeInt(EXTENDED_SIZE_MASK or GmsServiceBrokerBinderProxy.FIELD_CALLING_PACKAGE)
        val fieldSizePos = patched.dataPosition()
        patched.writeInt(0)
        val strStart = patched.dataPosition()
        patched.writeString(hostPackageName)
        val strEnd = patched.dataPosition()
        patched.setDataPosition(fieldSizePos)
        patched.writeInt(strEnd - strStart)
        patched.setDataPosition(strEnd)

        val delta = (strEnd - fieldSpan.headerPos) - (fieldSpan.dataEnd - fieldSpan.headerPos)
        val suffixLen = source.dataSize() - fieldSpan.dataEnd
        if (suffixLen > 0) {
            patched.appendFrom(source, fieldSpan.dataEnd, suffixLen)
        }
        val newObjSize = objSize + delta
        if (objHasExtSize) {
            patched.setDataPosition(objHeaderPos + Int.SIZE_BYTES)
            patched.writeInt(newObjSize)
        } else {
            patched.setDataPosition(objHeaderPos)
            patched.writeInt((newObjSize shl 16) or (objHeader and SHORT_MASK))
        }
        patched.setDataPosition(0)
        return patched
    }

    private fun readSafeParcelSize(parcel: Parcel, header: Int): Int =
        if ((header and EXTENDED_SIZE_MASK) != EXTENDED_SIZE_MASK) {
            (header ushr 16) and SHORT_MASK
        } else {
            parcel.readInt()
        }
}
