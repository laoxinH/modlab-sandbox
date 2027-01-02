package com.modlab.sandbox.core.common.icon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.modlab.sandbox.core.model.IconBadgePolicy

/**
 * Thread-safe in-memory LRU cache of decoded and badge-composited virtual app icons.
 *
 * Cache keys incorporate `iconPath`, badge enabled flag, badge corner position, badge style,
 * and output pixel size so preference updates immediately resolve distinct entries without stale renders.
 */
class SandboxIconMemoryCache(maxSizeKb: Int = DEFAULT_MAX_SIZE_KB) {
    private val cache = object : LruCache<String, Bitmap>(maxSizeKb.coerceAtLeast(MIN_CACHE_SIZE_KB)) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / BYTES_PER_KB).coerceAtLeast(1)
    }

    /**
     * Returns the cached badged icon bitmap or decodes [iconPath] via [BitmapFactory.decodeFile],
     * renders it through [SandboxIconBadgeRenderer.render], caches it, and returns the result.
     */
    fun getOrLoad(
        iconPath: String?,
        policy: IconBadgePolicy,
        sizePx: Int = SandboxIconBadgeRenderer.DEFAULT_OUTPUT_SIZE_PX,
    ): Bitmap? {
        require(sizePx > 0) { "sizePx must be positive, was $sizePx" }
        if (iconPath.isNullOrBlank()) return null

        val key = buildCacheKey(iconPath, policy, sizePx)
        return cache.get(key)?.takeUnless(Bitmap::isRecycled) ?: loadAndCache(key, iconPath, policy, sizePx)
    }

    /**
     * Looks up a cached bitmap without performing disk I/O.
     */
    fun get(
        iconPath: String,
        policy: IconBadgePolicy,
        sizePx: Int = SandboxIconBadgeRenderer.DEFAULT_OUTPUT_SIZE_PX,
    ): Bitmap? {
        require(sizePx > 0) { "sizePx must be positive, was $sizePx" }
        return cache.get(buildCacheKey(iconPath, policy, sizePx))?.takeUnless(Bitmap::isRecycled)
    }

    /**
     * Looks up a cached bitmap by arbitrary [cacheKey] without performing I/O.
     */
    fun getByKey(cacheKey: String): Bitmap? = cache.get(cacheKey)?.takeUnless(Bitmap::isRecycled)

    /**
     * Returns the cached bitmap for [cacheKey] or computes, caches, and returns it via [loader].
     */
    fun getOrCompute(cacheKey: String, loader: () -> Bitmap?): Bitmap? {
        cache.get(cacheKey)?.takeUnless(Bitmap::isRecycled)?.let { return it }
        val loaded = loader() ?: return null
        if (!loaded.isRecycled) {
            cache.put(cacheKey, loaded)
        }
        return loaded
    }

    /**
     * Evicts all cached icon entries for a specific [iconPath] across all badge policies and sizes.
     */
    fun evictPath(iconPath: String) {
        val prefix = "$iconPath|"
        cache.snapshot().keys
            .filter { it.startsWith(prefix) }
            .forEach(cache::remove)
    }

    /**
     * Evicts all entries from the memory cache.
     */
    fun evictAll() {
        cache.evictAll()
    }

    private fun loadAndCache(key: String, iconPath: String, policy: IconBadgePolicy, sizePx: Int): Bitmap? {
        val decoded = BitmapFactory.decodeFile(iconPath) ?: return null
        val rendered = SandboxIconBadgeRenderer.render(decoded, policy, sizePx)
        if (decoded !== rendered) {
            decoded.recycle()
        }
        cache.put(key, rendered)
        return rendered
    }

    companion object {
        const val DEFAULT_MAX_SIZE_KB = 8 * 1024
        private const val MIN_CACHE_SIZE_KB = 64
        private const val BYTES_PER_KB = 1024

        val shared: SandboxIconMemoryCache by lazy { SandboxIconMemoryCache() }

        fun buildCacheKey(iconPath: String, policy: IconBadgePolicy, sizePx: Int): String =
            "$iconPath|${policy.enabled}|${policy.position.name}|${policy.style.name}|$sizePx"
    }
}
