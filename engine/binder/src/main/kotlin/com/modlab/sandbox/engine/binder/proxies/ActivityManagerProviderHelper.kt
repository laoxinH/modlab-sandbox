package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.InvocationContext

/**
 * Helper extracted from [ActivityManagerProxy] for resolving virtual ContentProvider authorities
 * and wrapping returned `ContentProviderHolder.provider` handles in [ContentProviderProxy].
 */
internal class ActivityManagerProviderHelper(
    private val serviceName: String,
    private val binderContext: BinderContext,
    private val onError: (methodName: String, code: String, message: String, cause: Throwable?) -> Unit,
) {
    fun resolveAndRewriteProviderAuthority(
        invocation: InvocationContext,
        delegate: ContentProviderResolutionDelegate?,
    ): ResolvedStubProvider? {
        val activeDelegate = delegate ?: return null
        val primary = findMatchingAuthority(invocation, activeDelegate, allowGuestPackageName = false)
        return primary ?: findMatchingAuthority(invocation, activeDelegate, allowGuestPackageName = true)
    }

    private fun findMatchingAuthority(
        invocation: InvocationContext,
        delegate: ContentProviderResolutionDelegate,
        allowGuestPackageName: Boolean,
    ): ResolvedStubProvider? {
        val stringIndices = invocation.args.indices.filter { invocation.args[it] is String }
        for (index in stringIndices) {
            val candidate = invocation.args[index] as? String ?: continue
            val isSkipped = if (allowGuestPackageName) {
                candidate != binderContext.guestPackageName ||
                    (stringIndices.size >= 2 && index == stringIndices.first())
            } else {
                shouldSkipAuthorityCandidate(candidate)
            }
            if (!isSkipped) {
                val resolved = delegate.resolveStubProvider(candidate)
                if (resolved != null) {
                    invocation.args[index] = resolved.stubAuthority
                    return resolved
                }
            }
        }
        return null
    }

    private fun shouldSkipAuthorityCandidate(candidate: String): Boolean {
        if (candidate.isBlank()) return true
        if (candidate == binderContext.hostPackageName || candidate == binderContext.guestPackageName) return true
        val hostProcessPrefix = "${binderContext.hostPackageName}:"
        val guestProcessPrefix = "${binderContext.guestPackageName}:"
        return candidate.startsWith(hostProcessPrefix) || candidate.startsWith(guestProcessPrefix)
    }

    fun wrapContentProviderHolder(
        holder: Any,
        providerProxy: ContentProviderProxy,
        methodName: String,
        targetGuestAuthority: String?,
    ) {
        val providerResult = BinderReflection.getFieldValue(holder, holder.javaClass, "provider", serviceName)
        val rawProvider = (providerResult as? AppResult.Success)?.data ?: return
        when (val wrapped = providerProxy.wrap(rawProvider, targetGuestAuthority = targetGuestAuthority)) {
            is AppResult.Success -> {
                val setResult = BinderReflection.setFieldValue(
                    target = holder,
                    clazz = holder.javaClass,
                    fieldName = "provider",
                    value = wrapped.data,
                    serviceName = serviceName,
                )
                if (setResult is AppResult.Failure) {
                    onError(
                        methodName,
                        BinderErrorCodes.REFLECTION_FIELD_FAILED,
                        "Unable to replace ContentProviderHolder.provider",
                        setResult.error.cause,
                    )
                }
            }

            is AppResult.Failure -> {
                onError(
                    methodName,
                    wrapped.error.code,
                    wrapped.error.message,
                    wrapped.error.cause,
                )
            }
        }
    }
}
