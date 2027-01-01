package com.modlab.sandbox.engine.binder

import android.content.AttributionSource
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * Flags controlling which argument categories [TypeBasedArgRewriter] rewrites for a Binder call.
 */
data class RewriteOptions(
    val rewritePackageNames: Boolean = true,
    val rewriteComponentNames: Boolean = true,
    val rewriteIntents: Boolean = true,
    val rewriteAttributionSources: Boolean = true,
    val rewriteUris: Boolean = true,
) {
    companion object {
        val DEFAULT = RewriteOptions()
        val PACKAGE_AND_ATTRIBUTION_ONLY = RewriteOptions(
            rewritePackageNames = true,
            rewriteComponentNames = false,
            rewriteIntents = false,
            rewriteAttributionSources = true,
            rewriteUris = false,
        )
    }
}

/**
 * Summary of type-matched rewrites performed on a single Binder invocation argument array.
 */
data class RewriteStats(
    val packageNames: Int = 0,
    val componentNames: Int = 0,
    val intents: Int = 0,
    val attributionSources: Int = 0,
    val uris: Int = 0,
) {
    val total: Int
        get() = packageNames + componentNames + intents + attributionSources + uris
}

/**
 * Platform factory abstraction so Android framework object construction can be substituted in pure JVM unit tests.
 */
internal interface AndroidArgFactory {
    fun createComponentName(packageName: String, className: String): ComponentName

    fun rebuildAttributionSource(
        source: AttributionSource,
        newPackageName: String?,
        newUid: Int,
        newNext: AttributionSource?,
    ): AttributionSource

    fun replaceUriAuthority(uri: Uri, newAuthority: String): Uri
}

internal object DefaultAndroidArgFactory : AndroidArgFactory {
    override fun createComponentName(packageName: String, className: String): ComponentName =
        ComponentName(packageName, className)

    override fun rebuildAttributionSource(
        source: AttributionSource,
        newPackageName: String?,
        newUid: Int,
        newNext: AttributionSource?,
    ): AttributionSource = AttributionSource.Builder(newUid)
        .setPid(source.pid)
        .setPackageName(newPackageName)
        .setAttributionTag(source.attributionTag)
        .apply { applyDeviceIdIfSupported(this, source) }
        .setNext(newNext)
        .build()

    internal fun applyDeviceIdIfSupported(
        builder: AttributionSource.Builder,
        source: AttributionSource,
        sdkInt: Int = Build.VERSION.SDK_INT,
        onCopyDeviceId: (AttributionSource.Builder, AttributionSource) -> Unit = ::copyDeviceIdOnApi35,
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.VANILLA_ICE_CREAM) return false
        onCopyDeviceId(builder, source)
        return true
    }

    private fun copyDeviceIdOnApi35(builder: AttributionSource.Builder, source: AttributionSource) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            builder.setDeviceId(source.deviceId)
        }
    }

    override fun replaceUriAuthority(uri: Uri, newAuthority: String): Uri =
        uri.buildUpon().authority(newAuthority).build()
}

/**
 * Type-based argument rewriter engine avoiding fragile hardcoded parameter indices across Android 14–17+.
 */
internal class ArgRewriterEngine(private val factory: AndroidArgFactory = DefaultAndroidArgFactory) {
    fun rewritePackageNameArgs(args: Array<Any?>, guestPackage: String, hostPackage: String): Int {
        var rewritten = 0
        for (index in args.indices) {
            when (val arg = args[index]) {
                is String -> {
                    if (arg == guestPackage) {
                        args[index] = hostPackage
                        rewritten++
                    }
                }

                is Array<*> -> rewritten += rewriteStringArray(arg, guestPackage, hostPackage)
            }
        }
        return rewritten
    }

    fun rewriteComponentNameArgs(args: Array<Any?>, guestPackage: String, hostPackage: String): Int {
        var rewritten = 0
        for (index in args.indices) {
            val component = args[index] as? ComponentName ?: continue
            if (component.packageName == guestPackage) {
                args[index] = factory.createComponentName(hostPackage, component.className)
                rewritten++
            }
        }
        return rewritten
    }

    fun rewriteIntentArgs(args: Array<Any?>, context: BinderContext): Int {
        var rewritten = 0
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Intent -> if (rewriteIntent(arg, context)) rewritten++
                is Array<*> -> rewritten += rewriteIntentArray(arg, context)
            }
        }
        return rewritten
    }

    fun rewriteAttributionSourceArgs(args: Array<Any?>, context: BinderContext): Int {
        var rewritten = 0
        for (index in args.indices) {
            val source = args[index] as? AttributionSource ?: continue
            val updated = rewriteAttributionSourceRecursive(source, context, depth = 0)
            if (updated !== source) {
                args[index] = updated
                rewritten++
            }
        }
        return rewritten
    }

    fun rewriteUriArgs(args: Array<Any?>, authorityMappings: Map<String, String>): Int {
        if (authorityMappings.isEmpty()) return 0
        var rewritten = 0
        for (index in args.indices) {
            when (val arg = args[index]) {
                is Uri -> {
                    val mapped = rewriteUri(arg, authorityMappings)
                    if (mapped !== arg) {
                        args[index] = mapped
                        rewritten++
                    }
                }

                is Array<*> -> rewritten += rewriteUriArray(arg, authorityMappings)
            }
        }
        return rewritten
    }

    fun rewriteAll(
        args: Array<Any?>,
        context: BinderContext,
        options: RewriteOptions = RewriteOptions.DEFAULT,
    ): RewriteStats {
        val pkgCount = if (options.rewritePackageNames) {
            rewritePackageNameArgs(args, context.guestPackageName, context.hostPackageName)
        } else {
            0
        }
        val compCount = if (options.rewriteComponentNames) {
            rewriteComponentNameArgs(args, context.guestPackageName, context.hostPackageName)
        } else {
            0
        }
        val intentCount = if (options.rewriteIntents) {
            rewriteIntentArgs(args, context)
        } else {
            0
        }
        val attrCount = if (options.rewriteAttributionSources) {
            rewriteAttributionSourceArgs(args, context)
        } else {
            0
        }
        val uriCount = if (options.rewriteUris) {
            rewriteUriArgs(args, context.authorityMappings)
        } else {
            0
        }
        return RewriteStats(
            packageNames = pkgCount,
            componentNames = compCount,
            intents = intentCount,
            attributionSources = attrCount,
            uris = uriCount,
        )
    }

    internal fun rewriteIntent(intent: Intent, context: BinderContext, depth: Int = 0): Boolean {
        if (depth >= MAX_RECURSION_DEPTH) return false
        var changed = false
        if (intent.`package` == context.guestPackageName) {
            intent.setPackage(context.hostPackageName)
            changed = true
        }
        val component = intent.component
        if (component != null && component.packageName == context.guestPackageName) {
            intent.component = factory.createComponentName(context.hostPackageName, component.className)
            changed = true
        }
        val data = intent.data
        if (data != null && context.authorityMappings.isNotEmpty()) {
            val mappedData = rewriteUri(data, context.authorityMappings)
            if (mappedData !== data) {
                intent.setData(mappedData)
                changed = true
            }
        }
        val selector = intent.selector
        if (selector != null && rewriteIntent(selector, context, depth + 1)) {
            changed = true
        }
        return changed
    }

    internal fun rewriteAttributionSourceRecursive(
        source: AttributionSource,
        context: BinderContext,
        depth: Int,
    ): AttributionSource {
        if (depth >= MAX_RECURSION_DEPTH) return source
        val originalNext = source.next
        val rewrittenNext = originalNext?.let {
            rewriteAttributionSourceRecursive(it, context, depth + 1)
        }
        val packageMatchesGuest = source.packageName == context.guestPackageName
        val uidNeedsFix = context.hostUid != BinderContext.UNSET_UID &&
            source.uid != context.hostUid &&
            (packageMatchesGuest || source.packageName == context.hostPackageName)
        val childChanged = rewrittenNext !== originalNext

        if (!packageMatchesGuest && !uidNeedsFix && !childChanged) {
            return source
        }
        val resolvedPackage = if (packageMatchesGuest) context.hostPackageName else source.packageName
        val resolvedUid = if (uidNeedsFix) context.hostUid else source.uid
        return factory.rebuildAttributionSource(
            source = source,
            newPackageName = resolvedPackage,
            newUid = resolvedUid,
            newNext = rewrittenNext,
        )
    }

    private fun rewriteUri(uri: Uri, authorityMappings: Map<String, String>): Uri {
        val authority = uri.authority ?: return uri
        val targetAuthority = authorityMappings[authority] ?: return uri
        return if (targetAuthority == authority) {
            uri
        } else {
            factory.replaceUriAuthority(uri, targetAuthority)
        }
    }

    private fun rewriteStringArray(array: Array<*>, guestPackage: String, hostPackage: String): Int {
        if (!array.isArrayOf<String>()) return 0
        @Suppress("UNCHECKED_CAST")
        val strings = array as Array<String?>
        var count = 0
        for (i in strings.indices) {
            if (strings[i] == guestPackage) {
                strings[i] = hostPackage
                count++
            }
        }
        return count
    }

    private fun rewriteIntentArray(array: Array<*>, context: BinderContext): Int {
        var count = 0
        for (item in array) {
            if (item is Intent && rewriteIntent(item, context)) {
                count++
            }
        }
        return count
    }

    private fun rewriteUriArray(array: Array<*>, authorityMappings: Map<String, String>): Int {
        if (!array.isArrayOf<Uri>()) return 0
        @Suppress("UNCHECKED_CAST")
        val uris = array as Array<Uri?>
        var count = 0
        for (i in uris.indices) {
            val uri = uris[i] ?: continue
            val mapped = rewriteUri(uri, authorityMappings)
            if (mapped !== uri) {
                uris[i] = mapped
                count++
            }
        }
        return count
    }

    companion object {
        private const val MAX_RECURSION_DEPTH = 8
    }
}

/**
 * Type-based argument rewriter avoiding fragile hardcoded parameter indices across Android 15-17+.
 */
object TypeBasedArgRewriter {
    private val defaultEngine = ArgRewriterEngine(DefaultAndroidArgFactory)

    fun rewritePackageNameArgs(args: Array<Any?>, guestPackage: String, hostPackage: String): Int =
        defaultEngine.rewritePackageNameArgs(args, guestPackage, hostPackage)

    fun rewriteComponentNameArgs(args: Array<Any?>, guestPackage: String, hostPackage: String): Int =
        defaultEngine.rewriteComponentNameArgs(args, guestPackage, hostPackage)

    fun rewriteIntentArgs(args: Array<Any?>, context: BinderContext): Int =
        defaultEngine.rewriteIntentArgs(args, context)

    fun rewriteAttributionSourceArgs(args: Array<Any?>, context: BinderContext): Int =
        defaultEngine.rewriteAttributionSourceArgs(args, context)

    fun rewriteUriArgs(args: Array<Any?>, authorityMappings: Map<String, String>): Int =
        defaultEngine.rewriteUriArgs(args, authorityMappings)

    fun rewriteAll(
        args: Array<Any?>,
        context: BinderContext,
        options: RewriteOptions = RewriteOptions.DEFAULT,
    ): RewriteStats = defaultEngine.rewriteAll(args, context, options)
}
