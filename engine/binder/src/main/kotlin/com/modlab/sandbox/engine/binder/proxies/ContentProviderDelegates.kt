package com.modlab.sandbox.engine.binder.proxies

import android.net.Uri

/**
 * Cross-slot ContentProvider stub resolution result returned by [ContentProviderResolutionDelegate].
 */
data class ResolvedStubProvider(val guestAuthority: String, val stubAuthority: String, val slotIndex: Int)

/**
 * Optional delegate supplied by `engine:sandbox` to resolve a guest ContentProvider authority
 * into the target slot's `StubContentProvider$PN` authority before AMS dispatch.
 */
fun interface ContentProviderResolutionDelegate {
    fun resolveStubProvider(guestAuthority: String): ResolvedStubProvider?
}

/**
 * Optional URI and `call()` argument transformer used by [ContentProviderProxy] so `engine:binder`
 * stays decoupled from `engine:sandbox`'s lossless URI codec.
 */
interface ContentProviderUriTransformer {
    fun encodeGuestUri(uri: Uri): Uri

    fun decodeStubUri(uri: Uri): Uri

    fun rewriteCallArguments(methodName: String, args: Array<Any?>, targetGuestAuthority: String?): Array<Any?> = args

    fun rewriteCallArguments(
        methodName: String,
        args: Array<Any?>,
        paramTypes: Array<Class<*>>,
        targetGuestAuthority: String?,
    ): Array<Any?> = rewriteCallArguments(methodName, args, targetGuestAuthority)
}
