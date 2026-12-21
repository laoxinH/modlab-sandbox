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
        override fun rewriteStartIntent(methodName: String, intent: Intent): Intent? =
            rewriteIfVirtualActivity(intent, hasResultTo = false)

        override fun rewriteStartIntent(methodName: String, intent: Intent, hasResultTo: Boolean): Intent? =
            rewriteIfVirtualActivity(intent, hasResultTo = hasResultTo)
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
        return if (localComponent != null) {
            val targetSlot = resolveTargetSlot(
                targetPackageName = localComponent.packageName,
                targetProcessName = localComponent.processName,
                userId = request.packageRecord.userId,
            )
            registerResolvedStub(normalizedAuthority, targetSlot)
        } else {
            resolveCrossAppVirtualProvider(normalizedAuthority)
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
        authority in SYSTEM_AUTHORITIES || SYSTEM_AUTHORITY_PREFIXES.any { authority.startsWith(it) }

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

    private fun rewriteIfVirtualActivity(intent: Intent, hasResultTo: Boolean = false): Intent? {
        packageInstallInterceptor?.interceptIfPackageInstall(intent)?.let { return it }
        val resolved = resolveVirtualTarget(intent, VirtualComponentKind.ACTIVITY) ?: return null
        val targetSlot = resolveTargetSlot(
            targetPackageName = resolved.packageName,
            targetProcessName = resolved.processName,
            userId = request.packageRecord.userId,
        )
        val active = GuestContextIdentityPatcher.activeGuestActivity
        val differentGuestActivity = targetSlot == request.slotIndex &&
            active != null &&
            (active.first != resolved.packageName || active.second != resolved.className)
        val sameLane = differentGuestActivity &&
            StubComponentNames.activityLaneForTarget(active.second) ==
            StubComponentNames.activityLaneForTarget(resolved.className)
        val stripOuterSingleTop = differentGuestActivity
        // With distinct stub lanes the target activity has its own AMS component record, so
        // REORDER_TO_FRONT can safely reuse it. Only strip when both classes share a lane.
        val stripOuterReorderToFront = sameLane
        val stripOuterNewTask = shouldStripOuterNewTask(
            hasResultTo = hasResultTo,
            sameSlot = targetSlot == request.slotIndex,
            flags = intent.flags,
        )
        val rewritten = intentRewriter.rewriteActivityIntent(
            targetIntent = intent,
            slotIndex = targetSlot,
            targetPackageName = resolved.packageName,
            targetClassName = resolved.className,
            userId = request.packageRecord.userId,
            isTranslucent = resolved.isTranslucent,
            screenOrientation = resolved.screenOrientation,
            stripOuterSingleTop = stripOuterSingleTop,
            stripOuterReorderToFront = stripOuterReorderToFront,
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

    internal fun isSiblingVirtualBroadcastTarget(targetPackageName: String?): Boolean {
        val targetPkg = targetPackageName?.takeIf { it.isNotBlank() } ?: return false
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
            val guestPkg = request.packageRecord.packageName
            val resolvedPkg = when {
                packageStore.contains(component.packageName, userId) -> component.packageName

                component.packageName == request.hostPackageName &&
                    (
                        !component.className.startsWith("${request.hostPackageName}.") ||
                            componentResolver.resolveComponent(guestPkg, component.className, kind, userId) != null
                        ) -> guestPkg

                else -> null
            }
            resolvedPkg?.let { pkg ->
                val record = componentResolver.resolveComponent(pkg, component.className, kind, userId)
                ResolvedVirtualTarget(
                    packageName = pkg,
                    className = component.className,
                    processName = record?.processName ?: pkg,
                    isTranslucent = record?.isTranslucent == true,
                    screenOrientation = record?.screenOrientation
                        ?: VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED,
                    flags = record?.flags ?: 0,
                )
            }
        } else {
            resolveImplicitComponent(intent, kind, userId)?.let { matched ->
                ResolvedVirtualTarget(
                    packageName = matched.packageName,
                    className = matched.className,
                    processName = matched.processName,
                    isTranslucent = matched.isTranslucent,
                    screenOrientation = matched.screenOrientation,
                    flags = matched.flags,
                )
            }
        }
    }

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
        return componentResolver.resolveByQuery(query, kind, userId).firstOrNull()
    }

    internal fun isExternalSystemIntent(intent: Intent): Boolean {
        val action = intent.action
        return when {
            intent.component != null || !intent.`package`.isNullOrBlank() -> false
            action == null -> true
            action in EXTERNAL_SYSTEM_ACTIONS -> true
            else -> action == Intent.ACTION_VIEW && intent.scheme in WEB_SCHEMES
        }
    }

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
        private val SYSTEM_AUTHORITIES = setOf(
            "settings",
            "media",
            "downloads",
            "contacts",
            "call_log",
            "user_dictionary",
            "com.android.contacts",
            "com.android.calendar",
        )
        private val SYSTEM_AUTHORITY_PREFIXES = listOf("android.", "com.android.", "com.google.android.")
        private val EXTERNAL_SYSTEM_ACTIONS = setOf(
            Intent.ACTION_GET_CONTENT,
            Intent.ACTION_OPEN_DOCUMENT,
            Intent.ACTION_CREATE_DOCUMENT,
            Intent.ACTION_OPEN_DOCUMENT_TREE,
            Intent.ACTION_PICK,
            Intent.ACTION_CHOOSER,
            "android.provider.action.PICK_IMAGES",
        )
        private val WEB_SCHEMES = setOf("http", "https")
    }
}
