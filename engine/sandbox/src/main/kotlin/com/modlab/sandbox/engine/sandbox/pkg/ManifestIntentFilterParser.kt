package com.modlab.sandbox.engine.sandbox.pkg

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.util.AttributeSet
import android.util.TypedValue
import org.xmlpull.v1.XmlPullParser

/**
 * Parsed `<activity-alias>` entry extracted from an APK's compiled `AndroidManifest.xml`.
 */
data class ParsedActivityAlias(
    val aliasName: String,
    val targetActivity: String,
    val enabled: Boolean = true,
    val exported: Boolean? = null,
    val permission: String? = null,
    val icon: Int = 0,
    val labelRes: Int = 0,
    val intentFilters: List<VirtualIntentFilter> = emptyList(),
    val metaData: List<VirtualMetaEntry> = emptyList(),
)

/**
 * Full `<intent-filter>` and `<activity-alias>` declarations parsed from `AndroidManifest.xml`,
 * preserving alias identity so AOSP `<activity-alias>` launch semantics (`Intent.getComponent()`
 * keeping the alias name while `ActivityInfo.targetActivity` selects the concrete class) remain
 * intact inside virtualized processes.
 */
data class ParsedManifestIntentData(
    val intentFiltersByClass: Map<String, List<VirtualIntentFilter>> = emptyMap(),
    val activityAliases: List<ParsedActivityAlias> = emptyList(),
)

/**
 * Extracts `<intent-filter>` and `<activity-alias>` declarations from an APK's compiled
 * `AndroidManifest.xml`.
 */
object ManifestIntentFilterParser {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val MANIFEST_FILE = "AndroidManifest.xml"
    private const val TAG_ACTIVITY = "activity"
    private const val TAG_ACTIVITY_ALIAS = "activity-alias"
    private const val TAG_SERVICE = "service"
    private const val TAG_RECEIVER = "receiver"
    private const val TAG_INTENT_FILTER = "intent-filter"
    private const val TAG_META_DATA = "meta-data"
    private const val TAG_ACTION = "action"
    private const val TAG_CATEGORY = "category"
    private const val TAG_DATA = "data"

    private const val MAX_ASSET_COOKIES = 128
    private const val TAG_MANIFEST = "manifest"
    private const val ATTR_PACKAGE = "package"

    fun parseDetailsFromArchive(
        pm: PackageManager,
        appInfo: ApplicationInfo,
        packageName: String,
    ): ParsedManifestIntentData = runCatching {
        val resources = pm.getResourcesForApplication(appInfo)
        val assets = resources.assets
        val directCookie = findCookieForPath(assets, appInfo.sourceDir)
        if (directCookie > 0) {
            parseCookieManifest(assets, directCookie, packageName, resources)?.let { return@runCatching it }
        }
        for (cookie in 1..MAX_ASSET_COOKIES) {
            val parsed = parseCookieManifest(assets, cookie, packageName, resources)
            if (parsed != null) return@runCatching parsed
        }
        ParsedManifestIntentData()
    }.getOrDefault(ParsedManifestIntentData())

    fun parseFromArchive(
        pm: PackageManager,
        appInfo: ApplicationInfo,
        packageName: String,
    ): Map<String, List<VirtualIntentFilter>> =
        flattenAliasFiltersOntoTargets(parseDetailsFromArchive(pm, appInfo, packageName))

    private fun findCookieForPath(assets: android.content.res.AssetManager, path: String?): Int {
        if (path.isNullOrBlank()) return 0
        return runCatching {
            val method = assets.javaClass.getMethod("findCookieForPath", String::class.java)
            (method.invoke(assets, path) as? Int) ?: 0
        }.getOrDefault(0)
    }

    private fun parseCookieManifest(
        assets: android.content.res.AssetManager,
        cookie: Int,
        expectedPackage: String,
        resources: Resources?,
    ): ParsedManifestIntentData? = runCatching {
        assets.openXmlResourceParser(cookie, MANIFEST_FILE).use { parser ->
            if (!matchesManifestPackage(parser, expectedPackage)) {
                null
            } else {
                parseManifestDetails(expectedPackage, parser, resources)
            }
        }
    }.getOrNull()

    private fun matchesManifestPackage(parser: XmlPullParser, expectedPackage: String): Boolean {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == TAG_MANIFEST) {
                return parser.getAttributeValue(null, ATTR_PACKAGE) == expectedPackage
            }
            event = parser.next()
        }
        return false
    }

    internal fun parseManifestXml(packageName: String, parser: XmlPullParser): Map<String, List<VirtualIntentFilter>> =
        flattenAliasFiltersOntoTargets(parseManifestDetails(packageName, parser))

    internal fun parseManifestDetails(
        packageName: String,
        parser: XmlPullParser,
        resources: Resources? = null,
    ): ParsedManifestIntentData {
        val filtersByClass = LinkedHashMap<String, MutableList<VirtualIntentFilter>>()
        val aliases = mutableListOf<ParsedActivityAlias>()
        val state = ParseState()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> handleStartTag(packageName, parser, resources, state)
                XmlPullParser.END_TAG -> handleEndTag(parser.name, state, filtersByClass, aliases)
            }
            event = parser.next()
        }
        return ParsedManifestIntentData(
            intentFiltersByClass = filtersByClass,
            activityAliases = aliases,
        )
    }

    private fun flattenAliasFiltersOntoTargets(
        parsed: ParsedManifestIntentData,
    ): Map<String, List<VirtualIntentFilter>> {
        val flattened = LinkedHashMap<String, MutableList<VirtualIntentFilter>>()
        val aliasNames = parsed.activityAliases.mapTo(HashSet()) { it.aliasName }
        for ((className, filters) in parsed.intentFiltersByClass) {
            if (className !in aliasNames) {
                flattened.getOrPut(className) { mutableListOf() }.addAll(filters)
            }
        }
        for (alias in parsed.activityAliases) {
            if (alias.enabled && alias.intentFilters.isNotEmpty()) {
                flattened.getOrPut(alias.targetActivity) { mutableListOf() }.addAll(alias.intentFilters)
            }
        }
        return flattened
    }

    private fun handleStartTag(packageName: String, parser: XmlPullParser, resources: Resources?, state: ParseState) {
        when (parser.name) {
            TAG_ACTIVITY, TAG_SERVICE, TAG_RECEIVER -> {
                state.currentTargetClass = resolveTargetClass(packageName, parser.getAndroidAttr("name"))
                state.openAlias = null
            }

            TAG_ACTIVITY_ALIAS -> startActivityAlias(packageName, parser, resources, state)

            TAG_INTENT_FILTER -> if (state.currentTargetClass != null) {
                state.openFilter = MutableIntentFilter()
            }

            TAG_META_DATA -> if (state.openFilter == null) {
                state.openAlias?.let { alias ->
                    parseMetaDataTag(parser, resources)?.let(alias.metaData::add)
                }
            }

            else -> state.openFilter?.let { filter -> parseFilterChildTag(parser, filter) }
        }
    }

    private fun startActivityAlias(
        packageName: String,
        parser: XmlPullParser,
        resources: Resources?,
        state: ParseState,
    ) {
        val aliasName = resolveTargetClass(packageName, parser.getAndroidAttr("name"))
        val targetActivity = resolveTargetClass(packageName, parser.getAndroidAttr("targetActivity"))
        val enabled = parser.resolveBooleanAttr("enabled", resources) ?: true
        val exported = parser.resolveBooleanAttr("exported", resources)
        val permission = parser.getAndroidAttr("permission")?.takeIf { it.isNotBlank() }
        val icon = parser.resolveResourceIdAttr("icon")
        val labelRes = parser.resolveResourceIdAttr("label")
        val validAlias = aliasName != null && targetActivity != null
        state.currentTargetClass = if (validAlias) aliasName else null
        state.openAlias = if (validAlias) {
            MutableActivityAlias(
                aliasName = aliasName,
                targetActivity = targetActivity,
                enabled = enabled,
                exported = exported,
                permission = permission,
                icon = icon,
                labelRes = labelRes,
            )
        } else {
            null
        }
    }

    private fun parseFilterChildTag(parser: XmlPullParser, filter: MutableIntentFilter) {
        when (parser.name) {
            TAG_ACTION -> addNonBlank(parser.getAndroidAttr("name"), filter.actions)

            TAG_CATEGORY -> addNonBlank(parser.getAndroidAttr("name"), filter.categories)

            TAG_DATA -> {
                addNonBlank(parser.getAndroidAttr("scheme"), filter.schemes)
                addNonBlank(parser.getAndroidAttr("mimeType"), filter.mimeTypes)
                addNonBlank(parser.getAndroidAttr("host"), filter.authorities)
            }
        }
    }

    private fun resolveTargetClass(packageName: String, rawName: String?): String? =
        rawName?.let { AndroidApkPackageParser.normalizeClassName(packageName, it) }

    private fun addNonBlank(value: String?, target: MutableSet<String>) {
        if (!value.isNullOrBlank()) target.add(value)
    }

    private fun handleEndTag(
        tagName: String,
        state: ParseState,
        result: MutableMap<String, MutableList<VirtualIntentFilter>>,
        aliases: MutableList<ParsedActivityAlias>,
    ) {
        when (tagName) {
            TAG_INTENT_FILTER -> {
                val target = state.currentTargetClass
                val filter = state.openFilter?.toImmutable()
                if (target != null && filter != null) {
                    result.getOrPut(target) { mutableListOf() }.add(filter)
                    state.openAlias?.filters?.add(filter)
                }
                state.openFilter = null
            }

            TAG_ACTIVITY_ALIAS -> {
                state.openAlias?.let { aliases.add(it.toImmutable()) }
                state.openAlias = null
                state.currentTargetClass = null
                state.openFilter = null
            }

            TAG_ACTIVITY, TAG_SERVICE, TAG_RECEIVER -> {
                state.currentTargetClass = null
                state.openAlias = null
                state.openFilter = null
            }
        }
    }

    private fun XmlPullParser.getAndroidAttr(attrName: String): String? =
        getAttributeValue(ANDROID_NS, attrName) ?: getAttributeValue(null, "android:$attrName")

    private fun XmlPullParser.resolveBooleanAttr(attrName: String, resources: Resources?): Boolean? {
        val raw = getAndroidAttr(attrName)
        return when {
            raw == null -> null

            raw.equals("true", ignoreCase = true) || raw == "1" || raw == "-1" -> true

            raw.equals("false", ignoreCase = true) || raw == "0" -> false

            this is AttributeSet && resources != null -> {
                val resId = getAttributeResourceValue(ANDROID_NS, attrName, 0)
                if (resId != 0) runCatching { resources.getBoolean(resId) }.getOrNull() else null
            }

            else -> null
        }
    }

    private fun XmlPullParser.resolveResourceIdAttr(attrName: String): Int {
        if (this is AttributeSet) {
            val fromAttrSet = getAttributeResourceValue(ANDROID_NS, attrName, 0)
            if (fromAttrSet != 0) return fromAttrSet
        }
        val raw = getAndroidAttr(attrName)?.removePrefix("@")?.trim() ?: return 0
        return runCatching { Integer.decode(raw) }.getOrDefault(0)
    }

    private fun parseMetaDataTag(parser: XmlPullParser, resources: Resources?): VirtualMetaEntry? {
        val key = parser.getAndroidAttr("name")?.takeIf { it.isNotBlank() } ?: return null
        val resourceId = parser.resolveResourceIdAttr("resource")
        val valueResId = if (parser is AttributeSet) {
            parser.getAttributeResourceValue(ANDROID_NS, "value", 0)
        } else {
            0
        }
        return when {
            resourceId != 0 -> VirtualMetaEntry(key, VirtualMetaEntry.TYPE_INT, resourceId.toString())

            valueResId != 0 && resources != null ->
                resolveTypedMetaValue(key, valueResId, resources)
                    ?: parser.getAndroidAttr("value")?.let { parseLiteralMetaValue(key, it) }

            else -> parser.getAndroidAttr("value")?.let { parseLiteralMetaValue(key, it) }
        }
    }

    private fun resolveTypedMetaValue(key: String, resId: Int, resources: Resources): VirtualMetaEntry? = runCatching {
        val out = TypedValue()
        resources.getValue(resId, out, true)
        when (out.type) {
            TypedValue.TYPE_INT_BOOLEAN ->
                VirtualMetaEntry(key, VirtualMetaEntry.TYPE_BOOLEAN, (out.data != 0).toString())

            TypedValue.TYPE_FLOAT ->
                VirtualMetaEntry(key, VirtualMetaEntry.TYPE_FLOAT, out.float.toString())

            in TypedValue.TYPE_FIRST_INT..TypedValue.TYPE_LAST_INT ->
                VirtualMetaEntry(key, VirtualMetaEntry.TYPE_INT, out.data.toString())

            TypedValue.TYPE_STRING ->
                out.string?.toString()?.let { VirtualMetaEntry(key, VirtualMetaEntry.TYPE_STRING, it) }

            else -> null
        }
    }.getOrNull()

    private fun parseLiteralMetaValue(key: String, rawValue: String): VirtualMetaEntry = when {
        rawValue.equals("true", ignoreCase = true) || rawValue.equals("false", ignoreCase = true) ->
            VirtualMetaEntry(key, VirtualMetaEntry.TYPE_BOOLEAN, rawValue.lowercase())

        rawValue.toIntOrNull() != null ->
            VirtualMetaEntry(key, VirtualMetaEntry.TYPE_INT, rawValue)

        rawValue.toFloatOrNull() != null && ('.' in rawValue || 'e' in rawValue || 'E' in rawValue) ->
            VirtualMetaEntry(key, VirtualMetaEntry.TYPE_FLOAT, rawValue)

        else -> VirtualMetaEntry(key, VirtualMetaEntry.TYPE_STRING, rawValue)
    }

    private class ParseState {
        var currentTargetClass: String? = null
        var openFilter: MutableIntentFilter? = null
        var openAlias: MutableActivityAlias? = null
    }

    private class MutableActivityAlias(
        val aliasName: String,
        val targetActivity: String,
        val enabled: Boolean,
        val exported: Boolean?,
        val permission: String?,
        val icon: Int,
        val labelRes: Int,
    ) {
        val filters = mutableListOf<VirtualIntentFilter>()
        val metaData = mutableListOf<VirtualMetaEntry>()

        fun toImmutable(): ParsedActivityAlias = ParsedActivityAlias(
            aliasName = aliasName,
            targetActivity = targetActivity,
            enabled = enabled,
            exported = exported,
            permission = permission,
            icon = icon,
            labelRes = labelRes,
            intentFilters = filters.toList(),
            metaData = metaData.toList(),
        )
    }

    private class MutableIntentFilter {
        val actions = LinkedHashSet<String>()
        val categories = LinkedHashSet<String>()
        val schemes = LinkedHashSet<String>()
        val mimeTypes = LinkedHashSet<String>()
        val authorities = LinkedHashSet<String>()

        fun toImmutable(): VirtualIntentFilter? = if (actions.isEmpty() && categories.isEmpty()) {
            null
        } else {
            VirtualIntentFilter(
                actions = actions.toSet(),
                categories = categories.toSet(),
                schemes = schemes.toSet(),
                mimeTypes = mimeTypes.toSet(),
                authorities = authorities.toSet(),
            )
        }
    }
}
