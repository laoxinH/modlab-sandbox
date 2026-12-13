package com.modlab.sandbox.engine.sandbox.pkg

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import org.xmlpull.v1.XmlPullParser

/**
 * Extracts `<intent-filter>` declarations from an APK's compiled `AndroidManifest.xml`,
 * resolving `<activity-alias android:targetActivity>` entries onto their concrete Activity class
 * so [VirtualComponentResolver.resolveLauncherActivity] picks the real entry Activity instead
 * of falling back to the first declared Activity.
 */
object ManifestIntentFilterParser {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val MANIFEST_FILE = "AndroidManifest.xml"
    private const val TAG_ACTIVITY = "activity"
    private const val TAG_ACTIVITY_ALIAS = "activity-alias"
    private const val TAG_SERVICE = "service"
    private const val TAG_RECEIVER = "receiver"
    private const val TAG_INTENT_FILTER = "intent-filter"
    private const val TAG_ACTION = "action"
    private const val TAG_CATEGORY = "category"
    private const val TAG_DATA = "data"

    private const val MAX_ASSET_COOKIES = 128
    private const val TAG_MANIFEST = "manifest"
    private const val ATTR_PACKAGE = "package"

    fun parseFromArchive(
        pm: PackageManager,
        appInfo: ApplicationInfo,
        packageName: String,
    ): Map<String, List<VirtualIntentFilter>> = runCatching {
        val assets = pm.getResourcesForApplication(appInfo).assets
        val directCookie = findCookieForPath(assets, appInfo.sourceDir)
        if (directCookie > 0) {
            parseCookieManifest(assets, directCookie, packageName)?.let { return@runCatching it }
        }
        for (cookie in 1..MAX_ASSET_COOKIES) {
            val parsed = parseCookieManifest(assets, cookie, packageName)
            if (parsed != null) return@runCatching parsed
        }
        emptyMap()
    }.getOrDefault(emptyMap())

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
    ): Map<String, List<VirtualIntentFilter>>? = runCatching {
        assets.openXmlResourceParser(cookie, MANIFEST_FILE).use { parser ->
            if (!matchesManifestPackage(parser, expectedPackage)) {
                null
            } else {
                parseManifestXml(expectedPackage, parser)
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

    internal fun parseManifestXml(packageName: String, parser: XmlPullParser): Map<String, List<VirtualIntentFilter>> {
        val result = LinkedHashMap<String, MutableList<VirtualIntentFilter>>()
        val state = ParseState()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> handleStartTag(packageName, parser, state)
                XmlPullParser.END_TAG -> handleEndTag(parser.name, state, result)
            }
            event = parser.next()
        }
        return result
    }

    private fun handleStartTag(packageName: String, parser: XmlPullParser, state: ParseState) {
        when (parser.name) {
            TAG_ACTIVITY, TAG_SERVICE, TAG_RECEIVER -> {
                state.currentTargetClass = resolveTargetClass(packageName, parser.getAndroidAttr("name"))
            }

            TAG_ACTIVITY_ALIAS -> {
                val isAliasEnabled = !parser.getAndroidAttr("enabled").equals("false", ignoreCase = true)
                val target = if (isAliasEnabled) {
                    parser.getAndroidAttr("targetActivity") ?: parser.getAndroidAttr("name")
                } else {
                    null
                }
                state.currentTargetClass = resolveTargetClass(packageName, target)
            }

            TAG_INTENT_FILTER -> if (state.currentTargetClass != null) {
                state.openFilter = MutableIntentFilter()
            }

            else -> state.openFilter?.let { filter -> parseFilterChildTag(parser, filter) }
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
    ) {
        when (tagName) {
            TAG_INTENT_FILTER -> {
                val target = state.currentTargetClass
                val filter = state.openFilter?.toImmutable()
                if (target != null && filter != null) {
                    result.getOrPut(target) { mutableListOf() }.add(filter)
                }
                state.openFilter = null
            }

            TAG_ACTIVITY, TAG_ACTIVITY_ALIAS, TAG_SERVICE, TAG_RECEIVER -> {
                state.currentTargetClass = null
                state.openFilter = null
            }
        }
    }

    private fun XmlPullParser.getAndroidAttr(attrName: String): String? =
        getAttributeValue(ANDROID_NS, attrName) ?: getAttributeValue(null, "android:$attrName")

    private class ParseState {
        var currentTargetClass: String? = null
        var openFilter: MutableIntentFilter? = null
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
