package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent
import android.net.Uri
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.proxies.ActivityManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityServiceIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ActivityStartIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ContentProviderResolutionDelegate
import com.modlab.sandbox.engine.binder.proxies.ContentProviderUriTransformer
import com.modlab.sandbox.engine.binder.proxies.ResolvedStubProvider
import com.modlab.sandbox.engine.binder.proxies.VirtualBroadcastReceiverSupport
import com.modlab.sandbox.engine.sandbox.ipc.ComponentSlotResolutionPayload
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.SandboxIpcContract
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentQuery
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.StubProviderUriCodec
import com.modlab.sandbox.engine.sandbox.process.activityLaneForTarget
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
    private val packageInstallInterceptor: GuestPackageInstallInterceptor? = null,
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    private val resolvedSlotCache = ConcurrentHashMap<SlotRouteKey, ComponentSlotResolutionPayload>()
    private val authorityToStubMap = ConcurrentHashMap<String, String>()
    private val nonVirtualAuthorityCache = ConcurrentHashMap.newKeySet<String>()
    private val inFlightAuthorityLookups = ThreadLocal.withInitial { mutableSetOf<String>() }
    private val isolatedRouteDecider = IsolatedServiceRouteDecider(request, controlChannel, logger = logger)

    fun createStartActivityDelegate(): ActivityStartIntentDelegate = object : ActivityStartIntentDelegate {
        override fun rewriteStartIntent(methodName: String, intent: Intent): Intent? = rewriteIfVirtualActivity(intent)

        override fun rewriteStartIntent(methodName: String, intent: Intent, hasResultTo: Boolean): Intent? =
            rewriteIfVirtualActivity(intent, hasResultTo = hasResultTo)

        override fun rewriteStartIntent(
            methodName: String,
            intent: Intent,
            hasResultTo: Boolean,
            resolvedType: String?,
        ): Intent? = rewriteIfVirtualActivity(intent, hasResultTo = hasResultTo, resolvedType = resolvedType)
    }

    fun createServiceIntentDelegate(): ActivityServiceIntentDelegate =
        ActivityServiceIntentDelegate { methodName, intent ->
            when {
                methodName == "stopService" -> handleStopVirtualService(intent)

                methodName == ActivityManagerProxy.METHOD_INTENT_SENDER_ACTIVITY -> rewriteIfVirtualActivity(intent)

                methodName == ActivityManagerProxy.METHOD_INTENT_SENDER_SERVICE ||
                    methodName.contains("Service") -> rewriteIfVirtualService(intent)

                methodName == ActivityManagerProxy.METHOD_INTENT_SENDER_BROADCAST ||
                    methodName.startsWith("broadcastIntent") -> rewriteIfVirtualBroadcast(intent)

                methodName.startsWith("getIntentSender") ->
                    rewriteIfVirtualActivity(intent)
                        ?: rewriteIfVirtualService(intent)
                        ?: rewriteIfVirtualBroadcast(intent)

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
        ): Array<Any?> = rewriteProviderCallArgs(methodName, args, emptyArray(), targetGuestAuthority)

        override fun rewriteCallArguments(
            methodName: String,
            args: Array<Any?>,
            paramTypes: Array<Class<*>>,
            targetGuestAuthority: String?,
        ): Array<Any?> = rewriteProviderCallArgs(methodName, args, paramTypes, targetGuestAuthority)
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
        val normalizedAuthority = StubProviderUriCodec.stripUserIdPrefix(guestAuthority)
        val isHostInternal = normalizedAuthority.isBlank() ||
            normalizedAuthority == SandboxIpcContract.authority(request.hostPackageName) ||
            normalizedAuthority.startsWith("${request.hostPackageName}.") ||
            StubComponentNames.parseSlotIndexFromAuthority(normalizedAuthority) != null
        if (isHostInternal) return null
        val localComponent = componentResolver.resolveProviderByAuthority(
            authority = normalizedAuthority,
            userId = request.packageRecord.userId,
        )
        return when {
            localComponent == null -> resolveCrossAppVirtualProvider(normalizedAuthority)

            isPassThroughHostModule(localComponent.packageName) -> null

            else -> {
                val targetSlot = resolveTargetSlot(
                    targetPackageName = localComponent.packageName,
                    targetProcessName = localComponent.processName,
                    userId = request.packageRecord.userId,
                )
                registerResolvedStub(normalizedAuthority, targetSlot)
            }
        }
    }

    private fun resolveCrossAppVirtualProvider(normalizedAuthority: String): ResolvedStubProvider? {
        val inFlight = inFlightAuthorityLookups.get() ?: mutableSetOf()
        val shouldSkip = isKnownSystemAuthority(normalizedAuthority) ||
            normalizedAuthority in nonVirtualAuthorityCache ||
            normalizedAuthority in inFlight
        if (shouldSkip) return null
        val channel = controlChannel ?: return null
        inFlight.add(normalizedAuthority)
        return try {
            when (val remote = channel.resolveProviderAuthority(normalizedAuthority, request.packageRecord.userId)) {
                is AppResult.Success -> registerResolvedStub(normalizedAuthority, remote.data.slotIndex)

                is AppResult.Failure -> {
                    nonVirtualAuthorityCache.add(normalizedAuthority)
                    null
                }
            }
        } finally {
            inFlight.remove(normalizedAuthority)
        }
    }

    private fun registerResolvedStub(normalizedAuthority: String, targetSlot: Int): ResolvedStubProvider {
        val stubAuthority = StubComponentNames.stubProviderAuthority(request.hostPackageName, targetSlot)
        authorityToStubMap[normalizedAuthority] = stubAuthority
        intentRewriter.registerProviderAuthority(normalizedAuthority, targetSlot)
        return ResolvedStubProvider(
            guestAuthority = normalizedAuthority,
            stubAuthority = stubAuthority,
            slotIndex = targetSlot,
        )
    }

    private fun isKnownSystemAuthority(authority: String): Boolean =
        GuestSlotRoutingRules.isKnownSystemAuthority(authority)

    internal fun rewriteProviderCallArgs(
        methodName: String,
        args: Array<Any?>,
        paramTypes: Array<Class<*>> = emptyArray(),
        targetGuestAuthority: String? = null,
    ): Array<Any?> {
        val resolvedPair = resolveCallAuthorityPair(args, targetGuestAuthority) ?: return args
        return StubProviderUriCodec.rewriteProviderCallArguments(
            methodName = methodName,
            args = args,
            targetGuestAuthority = resolvedPair.first,
            stubAuthority = resolvedPair.second,
            paramTypes = paramTypes,
            callingGuestPackage = request.packageRecord.packageName,
        )
    }

    private fun resolveCallAuthorityPair(args: Array<Any?>, targetGuestAuthority: String?): Pair<String, String>? {
        val fromArgs = args.asSequence()
            .filterIsInstance<String>()
            .map(StubProviderUriCodec::stripUserIdPrefix)
            .filter { it.isNotBlank() && StubComponentNames.parseSlotIndexFromAuthority(it) == null }
            .firstNotNullOfOrNull { stripped -> lookupOrResolveStubAuthority(stripped)?.let { stripped to it } }
        if (fromArgs != null) return fromArgs
        val normalizedHint = targetGuestAuthority?.takeIf { it.isNotBlank() }
            ?.let(StubProviderUriCodec::stripUserIdPrefix)
        val fallbackStub = normalizedHint?.let(::lookupOrResolveStubAuthority) ?: return null
        return normalizedHint to fallbackStub
    }

    private fun lookupOrResolveStubAuthority(guestAuthority: String): String? =
        authorityToStubMap[guestAuthority] ?: resolveStubProvider(guestAuthority)?.stubAuthority

    private fun encodeVirtualShareUri(uri: Uri): Uri? = if (!uri.scheme.equals("content", ignoreCase = true)) {
        null
    } else {
        uri.authority?.let(StubProviderUriCodec::stripUserIdPrefix)
            ?.let(::lookupOrResolveStubAuthority)
            ?.let { StubProviderUriCodec.encodeGuestUri(it, uri).takeIf { encoded -> encoded != uri } }
    }

    private fun rewriteIfVirtualActivity(
        intent: Intent,
        hasResultTo: Boolean = false,
        resolvedType: String? = null,
    ): Intent? {
        val intercepted = packageInstallInterceptor?.interceptIfPackageInstall(intent, resolvedType)
            ?: GuestSystemSettingsIntentRewriter.rewriteIfSelfSettingsIntent(
                intent = intent,
                guestPackageName = request.packageRecord.packageName,
                hostPackageName = request.hostPackageName,
            )
        if (intercepted != null) return intercepted
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.ACTIVITY)
            ?: return GuestExternalShareUriRewriter.rewriteExternalIntentUris(intent, ::encodeVirtualShareUri)
        val targetSlot = resolveTargetSlot(resolved.packageName, resolved.processName, request.packageRecord.userId)
        val active = GuestContextIdentityPatcher.activeGuestActivity
        val differentGuestActivity = targetSlot == request.slotIndex &&
            active != null &&
            (active.first != resolved.packageName || active.second != resolved.className)
        val sameLane = differentGuestActivity &&
            StubComponentNames.activityLaneForTarget(active.second) ==
            StubComponentNames.activityLaneForTarget(resolved.className)
        val stripOuterNewTask = shouldStripOuterNewTask(hasResultTo, targetSlot == request.slotIndex, intent.flags)
        val rewritten = intentRewriter.rewriteActivityIntent(
            targetIntent = intent,
            slotIndex = targetSlot,
            targetPackageName = resolved.packageName,
            targetClassName = resolved.className,
            userId = request.packageRecord.userId,
            isTranslucent = resolved.isTranslucent,
            screenOrientation = resolved.screenOrientation,
            stripOuterSingleTop = differentGuestActivity,
            stripOuterReorderToFront = sameLane,
            stripOuterNewTask = stripOuterNewTask,
        )
        return (rewritten as? AppResult.Success)?.data
    }

    internal fun shouldStripOuterNewTask(hasResultTo: Boolean, sameSlot: Boolean, flags: Int): Boolean = hasResultTo &&
        sameSlot &&
        (flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0 &&
        (flags and Intent.FLAG_ACTIVITY_CLEAR_TASK) == 0 &&
        (flags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK) == 0

    private fun rewriteIfVirtualService(intent: Intent): Intent? {
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.SERVICE) ?: return null
        isolatedRouteDecider.tryRewriteIsolatedService(
            intent,
            resolved.packageName,
            resolved.className,
            resolved.processName,
            resolved.flags,
        )?.let { return it }
        val targetSlot = resolveTargetSlot(resolved.packageName, resolved.processName, request.packageRecord.userId)
        val rewritten = intentRewriter.rewriteServiceIntent(
            intent,
            targetSlot,
            resolved.packageName,
            resolved.className,
            request.packageRecord.userId,
        )
        return (rewritten as? AppResult.Success)?.data
    }

    private fun handleStopVirtualService(intent: Intent): Intent? {
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.SERVICE) ?: return null
        isolatedRouteDecider.tryRewriteStopIsolatedService(
            intent,
            resolved.packageName,
            resolved.className,
            resolved.processName,
            resolved.flags,
        )?.let { return it }
        StubRuntimeHooks.serviceDispatcher?.stopVirtualService(resolved.packageName, resolved.className)
        return null
    }

    internal fun isPassThroughHostModule(targetPackageName: String?): Boolean {
        val pkg = targetPackageName?.takeIf { it.isNotBlank() } ?: return false
        return pkg != request.packageRecord.packageName && pkg in request.hostInstalledModulePackages
    }

    internal fun isSiblingVirtualBroadcastTarget(targetPackageName: String?): Boolean {
        val targetPkg = targetPackageName?.takeIf { it.isNotBlank() } ?: return false
        if (isPassThroughHostModule(targetPkg)) return false
        return targetPkg == request.packageRecord.packageName ||
            targetPkg in request.sandboxPackageNames ||
            packageStore.contains(targetPkg, request.packageRecord.userId)
    }

    private fun rewriteIfVirtualBroadcast(intent: Intent): Intent? {
        val targetPkg = intent.component?.packageName ?: intent.`package`
        if (!isSiblingVirtualBroadcastTarget(targetPkg)) return null
        return Intent(intent).apply {
            component = null
            setPackage(request.hostPackageName)
            putExtra(
                VirtualBroadcastReceiverSupport.EXTRA_SENT_FROM_PACKAGE,
                request.packageRecord.packageName,
            )
        }
    }

    private fun resolveVirtualTarget(intent: Intent, kind: VirtualComponentKind): ResolvedVirtualTarget? {
        val userId = request.packageRecord.userId
        val component = intent.component
        return if (component != null) {
            resolveExplicitVirtualTarget(component, kind, userId)
        } else {
            resolveImplicitComponent(intent, kind, userId)?.let(::toResolvedTarget)
        }
    }

    private fun resolveExplicitVirtualTarget(
        component: android.content.ComponentName,
        kind: VirtualComponentKind,
        userId: Int,
    ): ResolvedVirtualTarget? {
        val guestPkg = request.packageRecord.packageName
        val isHostAlias = component.packageName == request.hostPackageName &&
            (
                !component.className.startsWith("${request.hostPackageName}.") ||
                    componentResolver.resolveComponent(guestPkg, component.className, kind, userId) != null
                )
        val resolvedPkg = when {
            isPassThroughHostModule(component.packageName) -> null
            packageStore.contains(component.packageName, userId) -> component.packageName
            isHostAlias -> guestPkg
            else -> null
        } ?: return null
        val record = componentResolver.resolveComponent(resolvedPkg, component.className, kind, userId)
        return ResolvedVirtualTarget(
            packageName = resolvedPkg,
            className = component.className,
            processName = record?.processName ?: resolvedPkg,
            isTranslucent = record?.isTranslucent == true,
            screenOrientation = record?.screenOrientation ?: VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
            flags = record?.flags ?: 0,
        )
    }

    private fun toResolvedTarget(matched: VirtualComponentRecord): ResolvedVirtualTarget = ResolvedVirtualTarget(
        packageName = matched.packageName,
        className = matched.className,
        processName = matched.processName,
        isTranslucent = matched.isTranslucent,
        screenOrientation = matched.screenOrientation,
        flags = matched.flags,
    )

    private fun resolveImplicitComponent(
        intent: Intent,
        kind: VirtualComponentKind,
        userId: Int,
    ): VirtualComponentRecord? {
        if (isExternalSystemIntent(intent)) return null
        val action = intent.action ?: return null
        val query = VirtualIntentQuery(
            action = action,
            categories = intent.categories?.toSet().orEmpty(),
            packageName = intent.`package`,
            scheme = intent.scheme,
            mimeType = intent.type,
            authority = intent.data?.host,
        )
        return componentResolver.resolveByQuery(query, kind, userId)
            .firstOrNull { it.enabled && !isPassThroughHostModule(it.packageName) }
    }

    internal fun isExternalSystemIntent(intent: Intent): Boolean = GuestSlotRoutingRules.isExternalSystemIntent(intent)

    private data class SlotRouteKey(val packageName: String, val processName: String, val userId: Int)

    private data class ResolvedVirtualTarget(
        val packageName: String,
        val className: String,
        val processName: String,
        val isTranslucent: Boolean,
        val screenOrientation: Int = VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
        val flags: Int = 0,
    )

    companion object {
        private const val TAG = "GuestSlotRouter"
    }
}
