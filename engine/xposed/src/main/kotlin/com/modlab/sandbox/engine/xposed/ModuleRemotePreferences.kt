package com.modlab.sandbox.engine.xposed

import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit

/**
 * Pure-Kotlin thread-safe, file-backed [SharedPreferences] powering `XposedInterface.getRemotePreferences(group)`.
 *
 * Supports all Android `SharedPreferences` value types (`Boolean`, `Int`, `Long`, `Float`,
 * `String`, `Set<String>`), atomic temp-file persistence, and change listener notifications.
 */
class ModuleRemotePreferences(private val storageFile: File? = null) : SharedPreferences {
    private val lock = Any()
    private val values = LinkedHashMap<String, Any>()
    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()
    private var lastLoadedStamp: DiskFileStamp? = null

    init {
        loadFromDiskLocked()
    }

    override fun getAll(): MutableMap<String, *> = synchronized(lock) {
        reloadIfDiskChangedLocked()
        val snapshot = LinkedHashMap<String, Any>(values.size)
        for ((k, v) in values) {
            snapshot[k] = if (v is Set<*>) LinkedHashSet(v) else v
        }
        snapshot
    }

    override fun getString(key: String, defValue: String?): String? = synchronized(lock) {
        reloadIfDiskChangedLocked()
        values[key] as? String ?: defValue
    }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = synchronized(lock) {
        reloadIfDiskChangedLocked()
        val stored = values[key] as? Set<String> ?: return@synchronized defValues
        LinkedHashSet(stored)
    }

    override fun getInt(key: String, defValue: Int): Int = synchronized(lock) {
        reloadIfDiskChangedLocked()
        (values[key] as? Number)?.toInt() ?: defValue
    }

    override fun getLong(key: String, defValue: Long): Long = synchronized(lock) {
        reloadIfDiskChangedLocked()
        (values[key] as? Number)?.toLong() ?: defValue
    }

    override fun getFloat(key: String, defValue: Float): Float = synchronized(lock) {
        reloadIfDiskChangedLocked()
        (values[key] as? Number)?.toFloat() ?: defValue
    }

    override fun getBoolean(key: String, defValue: Boolean): Boolean = synchronized(lock) {
        reloadIfDiskChangedLocked()
        values[key] as? Boolean ?: defValue
    }

    override fun contains(key: String): Boolean = synchronized(lock) {
        reloadIfDiskChangedLocked()
        values.containsKey(key)
    }

    override fun edit(): SharedPreferences.Editor = RemotePrefsEditor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        if (listener != null) listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        if (listener != null) listeners.remove(listener)
    }

    internal fun snapshotAsHashMap(): HashMap<String, Any> = synchronized(lock) {
        reloadIfDiskChangedLocked()
        val copy = HashMap<String, Any>(values.size)
        for ((k, v) in values) {
            copy[k] = if (v is Set<*>) HashSet(v) else v
        }
        copy
    }

    internal fun applyRemoteUpdate(clearAll: Boolean, deletedKeys: Set<String>, putValues: Map<String, Any?>): Boolean {
        val staged = LinkedHashMap<String, Any?>(deletedKeys.size + putValues.size)
        for (key in deletedKeys) {
            staged[key] = null
        }
        for ((key, value) in putValues) {
            staged[key] = value
        }
        return applyModifications(clearAll, staged)
    }

    internal fun clearAndDeleteBackingFile() {
        val clearedKeys: List<String>
        synchronized(lock) {
            clearedKeys = values.keys.toList()
            values.clear()
            storageFile?.takeIf { it.exists() }?.delete()
            lastLoadedStamp = null
        }
        for (key in clearedKeys) {
            listeners.forEach { listener -> runCatching { listener.onSharedPreferenceChanged(this, key) } }
        }
    }

    private fun applyModifications(clearAll: Boolean, staged: Map<String, Any?>): Boolean {
        val changedKeys = mutableListOf<String>()
        val persisted: Boolean
        synchronized(lock) {
            reloadIfDiskChangedLocked()
            if (clearAll) {
                changedKeys.addAll(values.keys)
                values.clear()
            }
            for ((key, value) in staged) {
                if (value == null) {
                    if (values.remove(key) != null) changedKeys.add(key)
                } else {
                    val normalized = if (value is Set<*>) value.filterIsInstance<String>().toSet() else value
                    if (values[key] != normalized) {
                        values[key] = normalized
                        changedKeys.add(key)
                    }
                }
            }
            persisted = saveToDiskLocked()
        }
        for (key in changedKeys.distinct()) {
            listeners.forEach { listener -> runCatching { listener.onSharedPreferenceChanged(this, key) } }
        }
        return persisted
    }

    private fun reloadIfDiskChangedLocked() {
        val file = storageFile ?: return
        val currentStamp = readDiskStamp(file)
        if (currentStamp == null) {
            if (lastLoadedStamp != null) {
                values.clear()
                lastLoadedStamp = null
            }
            return
        }
        if (currentStamp != lastLoadedStamp) {
            loadFromDiskLocked()
        }
    }

    private fun loadFromDiskLocked() {
        val file = storageFile?.takeIf { it.isFile && it.canRead() } ?: return
        runCatching {
            val stampBefore = readDiskStamp(file)
            values.clear()
            file.readLines(Charsets.UTF_8).forEach { line ->
                parseEntryLine(line)?.let { (k, v) -> values[k] = v }
            }
            lastLoadedStamp = readDiskStamp(file) ?: stampBefore
        }
    }

    private fun saveToDiskLocked(): Boolean {
        val file = storageFile ?: return true
        return runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.${System.nanoTime()}.tmp")
            val content = buildString {
                for ((k, v) in values) {
                    appendLine(encodeEntryLine(k, v))
                }
            }
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            lastLoadedStamp = readDiskStamp(file)
            true
        }.getOrDefault(false)
    }

    private data class DiskFileStamp(val fileKey: Any?, val modifiedNanos: Long, val size: Long)

    private fun readDiskStamp(file: File): DiskFileStamp? {
        if (!file.isFile) return null
        return runCatching {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            DiskFileStamp(
                fileKey = attrs.fileKey(),
                modifiedNanos = attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS),
                size = attrs.size(),
            )
        }.getOrElse {
            DiskFileStamp(
                fileKey = null,
                modifiedNanos = file.lastModified() * NANOS_PER_MILLI,
                size = file.length(),
            )
        }
    }

    private inner class RemotePrefsEditor : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private var clearRequested = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { staged[key] = value }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            staged[key] = values?.toSet()
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { staged[key] = value }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { staged[key] = value }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { staged[key] = value }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { staged[key] = value }

        override fun remove(key: String): SharedPreferences.Editor = apply { staged[key] = null }

        override fun clear(): SharedPreferences.Editor = apply { clearRequested = true }

        override fun commit(): Boolean = applyModifications(clearRequested, LinkedHashMap(staged))

        override fun apply() {
            commit()
        }
    }

    companion object {
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val TYPE_STRING = "S"
        private const val TYPE_INT = "I"
        private const val TYPE_LONG = "L"
        private const val TYPE_FLOAT = "F"
        private const val TYPE_BOOL = "B"
        private const val TYPE_SET = "T"

        private fun encodeBase64(text: String): String =
            Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

        private fun decodeBase64(encoded: String): String = String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)

        private fun encodeEntryLine(key: String, value: Any): String {
            val encodedKey = encodeBase64(key)
            val (type, payload) = when (value) {
                is Boolean -> TYPE_BOOL to value.toString()
                is Int -> TYPE_INT to value.toString()
                is Long -> TYPE_LONG to value.toString()
                is Float -> TYPE_FLOAT to value.toBits().toString()
                is String -> TYPE_STRING to encodeBase64(value)
                is Set<*> -> TYPE_SET to value.filterIsInstance<String>().joinToString(",") { encodeBase64(it) }
                else -> TYPE_STRING to encodeBase64(value.toString())
            }
            return "$type:$encodedKey:$payload"
        }

        private fun parseEntryLine(line: String): Pair<String, Any>? {
            val firstSep = line.indexOf(':')
            val secondSep = if (firstSep > 0) line.indexOf(':', firstSep + 1) else -1
            if (firstSep <= 0 || secondSep <= firstSep) return null
            val type = line.substring(0, firstSep)
            val key = runCatching { decodeBase64(line.substring(firstSep + 1, secondSep)) }.getOrNull()
            val value = if (key != null) decodeTypedValue(type, line.substring(secondSep + 1)) else null
            return if (key != null && value != null) key to value else null
        }

        private fun decodeTypedValue(type: String, payload: String): Any? = when (type) {
            TYPE_BOOL -> payload.toBooleanStrictOrNull()
            TYPE_INT -> payload.toIntOrNull()
            TYPE_LONG -> payload.toLongOrNull()
            TYPE_FLOAT -> payload.toIntOrNull()?.let(Float::fromBits)
            TYPE_STRING -> runCatching { decodeBase64(payload) }.getOrNull()
            TYPE_SET -> decodeStringSet(payload)
            else -> null
        }

        private fun decodeStringSet(payload: String): Set<String> = if (payload.isEmpty()) {
            emptySet()
        } else {
            payload.split(',').mapNotNull { part -> runCatching { decodeBase64(part) }.getOrNull() }.toSet()
        }
    }
}

/**
 * Per-module directory-backed store for `getRemotePreferences`, `listRemoteFiles`, and `openRemoteFile`.
 */
class ModuleRemoteStorage(private val moduleStorageRoot: File) {
    private val prefsCache = ConcurrentHashMap<String, ModuleRemotePreferences>()

    fun getPreferences(group: String): SharedPreferences = getPreferencesInternal(group)

    fun snapshotMap(group: String): HashMap<String, Any> = getPreferencesInternal(group).snapshotAsHashMap()

    fun applyPreferencesUpdate(
        group: String,
        clearAll: Boolean,
        deletedKeys: Set<String>,
        putValues: Map<String, Any?>,
    ): Boolean = getPreferencesInternal(group).applyRemoteUpdate(clearAll, deletedKeys, putValues)

    fun deletePreferences(group: String) {
        val safeGroup = sanitizeToken(group.ifBlank { DEFAULT_GROUP })
        val removed = prefsCache.remove(safeGroup)
        if (removed != null) {
            removed.clearAndDeleteBackingFile()
        } else {
            val prefsFile = File(File(moduleStorageRoot, DIR_REMOTE_PREFS), "$safeGroup.prefs")
            prefsFile.takeIf { it.exists() }?.delete()
        }
    }

    private fun getPreferencesInternal(group: String): ModuleRemotePreferences {
        val safeGroup = sanitizeToken(group.ifBlank { DEFAULT_GROUP })
        return prefsCache.computeIfAbsent(safeGroup) {
            val prefsFile = File(File(moduleStorageRoot, DIR_REMOTE_PREFS), "$safeGroup.prefs")
            ModuleRemotePreferences(prefsFile)
        }
    }

    fun listFiles(): Array<String> {
        val dir = File(moduleStorageRoot, DIR_REMOTE_FILES)
        if (!dir.isDirectory) return emptyArray()
        return dir.listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sorted()
            ?.toTypedArray()
            ?: emptyArray()
    }

    fun openFile(name: String): ParcelFileDescriptor {
        val file = resolveSafeRemoteFile(name)
        if (!file.isFile) {
            throw FileNotFoundException("Remote file '$name' not found")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    fun openFileReadWrite(name: String): ParcelFileDescriptor {
        val file = resolveSafeRemoteFile(name)
        file.parentFile?.mkdirs()
        if (!file.exists()) {
            file.createNewFile()
        }
        return ParcelFileDescriptor.open(
            file,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE,
        )
    }

    fun deleteFile(name: String): Boolean {
        val file = runCatching { resolveSafeRemoteFile(name) }.getOrNull() ?: return false
        return file.isFile && file.delete()
    }

    internal fun resolveSafeRemoteFile(name: String): File {
        if (isUnsafeFileName(name)) {
            throw FileNotFoundException("Invalid remote file name: '$name'")
        }
        val filesDir = File(moduleStorageRoot, DIR_REMOTE_FILES)
        return File(filesDir, name)
    }

    private fun isUnsafeFileName(name: String): Boolean {
        val hasPathSeparator = '/' in name || '\\' in name
        val hasTraversal = name == "." || name == ".." || ".." in name
        return name.isBlank() || hasPathSeparator || hasTraversal
    }

    companion object {
        private const val DIR_REMOTE_PREFS = "remote_prefs"
        private const val DIR_REMOTE_FILES = "remote_files"
        private const val DEFAULT_GROUP = "default"

        internal fun sanitizeToken(raw: String): String =
            raw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(MAX_TOKEN_LENGTH).ifBlank { DEFAULT_GROUP }

        private const val MAX_TOKEN_LENGTH = 96
    }
}
