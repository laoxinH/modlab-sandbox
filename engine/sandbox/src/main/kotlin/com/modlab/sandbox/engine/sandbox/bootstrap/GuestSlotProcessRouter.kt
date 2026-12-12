package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent
import android.net.Uri
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.proxies.ActivityServiceIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ActivityStartIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ContentProviderResolutionDelegate
import com.modlab.sandbox.engine.binder.proxies.ContentProviderUriTransformer
import com.modlab.sandbox.engine.binder.proxies.ResolvedStubProvider
import com.modlab.sandbox.engine.sandbox.ipc.ComponentSlotResolutionPayload
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentQuery
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.StubProviderUriCodec
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import java.util.concurrent.ConcurrentHashMap

/**
 * Guest-side component & multi-process slot router extracted from [DefaultBinderProxyBootstrapStep].
 *
 * Routes `startActivity`, `startService`/`bindService`, and `getContentProvider` across process
 * slots (`:p0` <-> `:pM`) whenever a virtual component declares a different `processName` than the
 * current slot, and supplies lossless URI / `call()` authority transformation for `ContentProviderProxy`.
 */
internal class GuestSlotProcessRouter(
    private val request: GuestBootstrapRequest,
    private val packageStore: VirtualPackageStore,
    private val componentResolver: VirtualComponentResolver,
    private val intentRewriter: StubIntentRewriter,
    private val controlChannel: GuestControlChannel? = null,
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    private val resolvedSlotCache = ConcurrentHashMap<SlotRouteKey, ComponentSlotResolutionPayload>()
    private val authorityToStubMap = ConcurrentHashMap<String, String>()

    fun createStartActivityDelegate(): ActivityStartIntentDelegate =
        ActivityStartIntentDelegate { _, intent -> rewriteIfVirtualActivity(intent) }

    fun createServiceIntentDelegate(): ActivityServiceIntentDelegate =
        ActivityServiceIntentDelegate { methodName, intent ->
            when {
                methodName == "stopService" -> handleStopVirtualService(intent)
                methodName.contains("Service") -> rewriteIfVirtualService(intent)
                else -> null
            }
        }

    fun createContentProviderResolutionDelegate(): ContentProviderResolutionDelegate =
        ContentProviderResolutionDelegate { guestAuthority -> resolveStubProvider(guestAuthority) }

    fun createContentProviderUriTransformer(): ContentProviderUriTransformer = object : ContentProviderUriTransformer {
        override fun encodeGuestUri(uri: Uri): Uri {
            val guestAuthority = uri.authority ?: return uri
            val stubAuthority = lookupOrResolveStubAuthority(guestAuthority) ?: return uri
            return StubProviderUriCodec.encodeGuestUri(stubAuthority, uri)
        }

        override fun decodeStubUri(uri: Uri): Uri = StubProviderUriCodec.decodeStubUriOrSelf(uri)

        override fun rewriteCallArguments(
            methodName: String,
            args: Array<Any?>,
            targetGuestAuthority: String?,
        ): Array<Any?> = rewriteProviderCallArgs(methodName, args, targetGuestAuthority)
    }

    internal fun resolveTargetSlot(targetPackageName: String, targetProcessName: String?, userId: Int): Int {
        val normalizedTarget = ProcessSlotPool.normalizeProcessName(targetPackageName, targetProcessName)
        val sameProcess = targetPackageName == request.packageRecord.packageName &&
            normalizedTarget == request.resolvedProcessName &&
            userId == request.packageRecord.userId
        val key = SlotRouteKey(targetPackageName, normalizedTarget, userId)
        val cached = resolvedSlotCache[key]
        val channel = controlChannel
        return when {
            sameProcess -> request.slotIndex
            cached != null -> cached.slotIndex
            channel == null -> request.slotIndex
            else -> queryHostForComponentSlot(channel, key, targetPackageName, normalizedTarget, userId)
        }
    }

    private fun queryHostForComponentSlot(
        channel: GuestControlChannel,
        key: SlotRouteKey,
        targetPackageName: String,
        normalizedTarget: String,
        userId: Int,
    ): Int = when (val resolved = channel.resolveComponentSlot(targetPackageName, normalizedTarget, userId)) {
        is AppResult.Success -> {
            resolvedSlotCache[key] = resolved.data
            resolved.data.slotIndex
        }

        is AppResult.Failure -> {
            logger.w(
                TAG,
                "Failed to resolve remote component slot; falling back to local slot",
                mapOf(
                    "packageName" to targetPackageName,
                    "processName" to normalizedTarget,
                    "code" to resolved.error.code,
                ),
            )
            request.slotIndex
        }
    }

    internal fun resolveStubProvider(guestAuthority: String): ResolvedStubProvider? {
        val isStubOrBlank = guestAuthority.isBlank() ||
            StubComponentNames.parseSlotIndexFromAuthority(guestAuthority) != null
        val component = if (isStubOrBlank) {
            null
        } else {
            componentResolver.resolveProviderByAuthority(
                authority = guestAuthority,
                userId = request.packageRecord.userId,
            )
        }
        if (component == null) return null
        val targetSlot = resolveTargetSlot(
            targetPackageName = component.packageName,
            targetProcessName = component.processName,
            userId = request.packageRecord.userId,
        )
        val stubAuthority = StubComponentNames.stubProviderAuthority(request.hostPackageName, targetSlot)
        authorityToStubMap[guestAuthority] = stubAuthority
        intentRewriter.registerProviderAuthority(guestAuthority, targetSlot)
        return ResolvedStubProvider(
            guestAuthority = guestAuthority,
            stubAuthority = stubAuthority,
            slotIndex = targetSlot,
        )
    }

    internal fun rewriteProviderCallArgs(
        methodName: String,
        args: Array<Any?>,
        targetGuestAuthority: String?,
    ): Array<Any?> {
        if (targetGuestAuthority.isNullOrBlank()) return args
        val stubAuthority = lookupOrResolveStubAuthority(targetGuestAuthority) ?: return args
        return StubProviderUriCodec.rewriteProviderCallArguments(
            methodName = methodName,
            args = args,
            targetGuestAuthority = targetGuestAuthority,
            stubAuthority = stubAuthority,
        )
    }

    private fun lookupOrResolveStubAuthority(guestAuthority: String): String? =
        authorityToStubMap[guestAuthority] ?: resolveStubProvider(guestAuthority)?.stubAuthority

    private fun rewriteIfVirtualActivity(intent: Intent): Intent? {
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.ACTIVITY) ?: return null
        val targetSlot = resolveTargetSlot(
            targetPackageName = resolved.packageName,
            targetProcessName = resolved.processName,
            userId = request.packageRecord.userId,
        )
        val rewritten = intentRewriter.rewriteActivityIntent(
            targetIntent = intent,
            slotIndex = targetSlot,
            targetPackageName = resolved.packageName,
            targetClassName = resolved.className,
            userId = request.packageRecord.userId,
            isTranslucent = resolved.isTranslucent,
        )
        return (rewritten as? AppResult.Success)?.data
    }

    private fun rewriteIfVirtualService(intent: Intent): Intent? {
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.SERVICE) ?: return null
        val targetSlot = resolveTargetSlot(
            targetPackageName = resolved.packageName,
            targetProcessName = resolved.processName,
            userId = request.packageRecord.userId,
        )
        val rewritten = intentRewriter.rewriteServiceIntent(
            targetIntent = intent,
            slotIndex = targetSlot,
            targetPackageName = resolved.packageName,
            targetClassName = resolved.className,
            userId = request.packageRecord.userId,
        )
        return (rewritten as? AppResult.Success)?.data
    }

    private fun handleStopVirtualService(intent: Intent): Intent? {
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.SERVICE) ?: return null
        StubRuntimeHooks.serviceDispatcher?.stopVirtualService(resolved.packageName, resolved.className)
        return null
    }

    private fun resolveVirtualTarget(intent: Intent, kind: VirtualComponentKind): ResolvedVirtualTarget? {
        val userId = request.packageRecord.userId
        val component = intent.component
        return if (component != null) {
            val guestPkg = request.packageRecord.packageName
            val resolvedPkg = when {
                packageStore.contains(component.packageName, userId) -> component.packageName

                component.packageName == request.hostPackageName &&
                    componentResolver.resolveComponent(guestPkg, component.className, kind, userId) != null -> guestPkg

                else -> null
            }
            resolvedPkg?.let { pkg ->
                val record = componentResolver.resolveComponent(pkg, component.className, kind, userId)
                ResolvedVirtualTarget(
                    packageName = pkg,
                    className = component.className,
                    processName = record?.processName ?: pkg,
                    isTranslucent = record?.isTranslucent == true,
                )
            }
        } else {
            resolveImplicitComponent(intent, kind, userId)?.let { matched ->
                ResolvedVirtualTarget(
                    packageName = matched.packageName,
                    className = matched.className,
                    processName = matched.processName,
                    isTranslucent = matched.isTranslucent,
                )
            }
        }
    }

    private fun resolveImplicitComponent(
        intent: Intent,
        kind: VirtualComponentKind,
        userId: Int,
    ): VirtualComponentRecord? {
        val query = VirtualIntentQuery(
            action = intent.action,
            categories = intent.categories?.toSet().orEmpty(),
            packageName = intent.`package`,
            scheme = intent.scheme,
            mimeType = intent.type,
        )
        return componentResolver.resolveByQuery(query, kind, userId).firstOrNull()
    }

    private data class SlotRouteKey(val packageName: String, val processName: String, val userId: Int)

    private data class ResolvedVirtualTarget(
        val packageName: String,
        val className: String,
        val processName: String,
        val isTranslucent: Boolean,
    )

    companion object {
        private const val TAG = "GuestSlotRouter"
    }
}
