package com.modlab.sandbox.engine.sandbox.runtime

import android.os.Binder
import android.os.Process
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.process.DecodedAndroidStubUri

/**
 * Enforces cross-UID isolation on `StubContentProvider$P0..P15` once
 * `android:grantUriPermissions="true"` is enabled so external apps receiving temporary share URI
 * grants cannot invoke internal `call()` methods or read private guest providers.
 */
class ExternalProviderAccessGuard(
    private val callingUidProvider: () -> Int = { runCatching { Binder.getCallingUid() }.getOrDefault(0) },
    private val myUidProvider: () -> Int = { runCatching { Process.myUid() }.getOrDefault(0) },
) {
    fun isExternalCaller(): Boolean = callingUidProvider() != myUidProvider()

    fun assertCallAllowed(method: String) {
        if (isExternalCaller()) {
            throw SecurityException("External UID access to StubContentProvider.call($method) is denied")
        }
    }

    fun assertBatchAllowed() {
        if (isExternalCaller()) {
            throw SecurityException("External UID access to StubContentProvider.applyBatch is denied")
        }
    }

    fun assertUriAccessAllowed(
        decoded: DecodedAndroidStubUri?,
        guestAuthority: String,
        component: VirtualComponentRecord?,
    ) {
        if (!isExternalCaller()) return
        if (decoded == null) {
            throw SecurityException("External UID must use an encoded stub provider URI")
        }
        val permitted = component != null &&
            component.enabled &&
            (component.grantUriPermissions || component.exported)
        if (!permitted) {
            throw SecurityException("External URI access denied for provider authority $guestAuthority")
        }
    }
}
