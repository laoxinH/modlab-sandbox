package com.modlab.sandbox.engine.binder.loopback

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel

/**
 * Lightweight in-process [Binder] wrapper whose [queryLocalInterface] returns a wrapped
 * [IInterface] (such as `ContentProviderProxy` or `PackageInstallerProxy`).
 *
 * When a local `IXxx$Stub.onTransact` loopback endpoint serializes an `IInterface` return value
 * into an in-process `reply` [Parcel] via `writeStrongBinder` / `writeStrongInterface`, returning
 * this [LocalInterfaceBinder] from `asBinder()` ensures `Stub.asInterface(reply.readStrongBinder())`
 * recovers the wrapped proxy via `queryLocalInterface` instead of unwrapping back to a raw
 * `BinderProxy`.
 */
internal class LocalInterfaceBinder(
    private val delegate: IBinder,
    private val localInterface: IInterface,
    private val descriptor: String,
) : Binder() {
    override fun getInterfaceDescriptor(): String = descriptor

    override fun queryLocalInterface(descriptor: String): IInterface? =
        if (descriptor == this.descriptor) localInterface else null

    override fun pingBinder(): Boolean = delegate.pingBinder()

    override fun isBinderAlive(): Boolean = delegate.isBinderAlive()

    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
        delegate.linkToDeath(recipient, flags)
    }

    override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean =
        delegate.unlinkToDeath(recipient, flags)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        delegate.transact(code, data, reply, flags)

    companion object {
        fun wrapOrFallback(rawTarget: Any, wrappedProxy: Any, descriptor: String): IBinder? {
            val realBinder = (rawTarget as? IInterface)?.asBinder() ?: return null
            val localIface = wrappedProxy as? IInterface ?: return realBinder
            return runCatching {
                LocalInterfaceBinder(realBinder, localIface, descriptor)
            }.getOrDefault(realBinder)
        }
    }
}
