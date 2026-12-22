package com.modlab.sandbox.engine.sandbox.bootstrap

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import java.lang.reflect.Field

/**
 * Abstraction for reading and writing the hidden Android 15+ [ApplicationInfo]`#sharedLibraryInfos`
 * list used by AOSP `LoadedApk.createOrUpdateClassLoaderLocked()` to attach `<uses-library>`
 * entries such as `org.apache.http.legacy`.
 */
interface SharedLibraryInfoAccessor {
    fun readSharedLibraryInfos(applicationInfo: ApplicationInfo?): List<Any>

    fun writeSharedLibraryInfos(applicationInfo: ApplicationInfo, infos: List<Any>)
}

/**
 * Reflection-backed [SharedLibraryInfoAccessor] operating on `ApplicationInfo.sharedLibraryInfos`.
 */
@SuppressLint("BlockedPrivateApi", "DiscouragedPrivateApi")
object ReflectiveSharedLibraryInfoAccessor : SharedLibraryInfoAccessor {
    private val sharedLibraryInfosField: Field? by lazy {
        runCatching {
            ApplicationInfo::class.java.getDeclaredField(FIELD_SHARED_LIBRARY_INFOS).apply {
                isAccessible = true
            }
        }.getOrNull()
    }

    override fun readSharedLibraryInfos(applicationInfo: ApplicationInfo?): List<Any> {
        val field = if (applicationInfo != null) sharedLibraryInfosField else null
        val raw = field?.let { f -> runCatching { f.get(applicationInfo) }.getOrNull() as? List<*> }
        return raw?.filterNotNull().orEmpty()
    }

    override fun writeSharedLibraryInfos(applicationInfo: ApplicationInfo, infos: List<Any>) {
        if (infos.isEmpty()) return
        val field = sharedLibraryInfosField ?: return
        runCatching { field.set(applicationInfo, ArrayList(infos)) }
    }

    /**
     * Merges guest and host `SharedLibraryInfo` entries, deduplicating by library name when
     * available (falling back to object equality) while preserving order.
     */
    fun mergeSharedLibraryInfos(existing: List<Any>, hostInfos: List<Any>): List<Any> {
        if (hostInfos.isEmpty()) return existing
        if (existing.isEmpty()) return hostInfos.distinctBy(::libraryDedupKey)
        val merged = ArrayList<Any>(existing.size + hostInfos.size)
        val seenKeys = LinkedHashSet<Any>()
        for (entry in existing + hostInfos) {
            if (seenKeys.add(libraryDedupKey(entry))) {
                merged.add(entry)
            }
        }
        return merged
    }

    private fun libraryDedupKey(info: Any): Any {
        val name = runCatching {
            info.javaClass.getMethod("getName").invoke(info) as? String
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() } ?: info
    }

    private const val FIELD_SHARED_LIBRARY_INFOS = "sharedLibraryInfos"
}
