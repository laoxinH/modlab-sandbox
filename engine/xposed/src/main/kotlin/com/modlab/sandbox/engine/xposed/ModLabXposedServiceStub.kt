package com.modlab.sandbox.engine.xposed

import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.modlab.sandbox.core.error.AppResult
import io.github.libxposed.service.HookedProcess
import io.github.libxposed.service.IHotReloadCallback
import io.github.libxposed.service.IXposedScopeCallback
import io.github.libxposed.service.IXposedService

/**
 * Host-side backend contract powering [ModLabXposedServiceStub], decoupled for pure JVM testing.
 */
interface XposedServiceBackend {
    val frameworkVersion: String
    val frameworkVersionCode: Long

    fun getScope(modulePackage: String): List<String>

    fun requestScope(modulePackage: String, packages: List<String>): AppResult<List<String>>

    fun removeScope(modulePackage: String, packages: List<String>): AppResult<Unit>

    fun getRunningTargets(modulePackage: String): List<HookedProcess> = emptyList()

    fun getFrameworkProperties(modulePackage: String): Long = ModLabXposedInterface.DEFAULT_FRAMEWORK_PROPERTIES
}

/**
 * Pure-Kotlin handler implementing all `IXposedService` (API 102) semantics so business logic can
 * be unit-tested on the JVM without instantiating `android.os.Binder`.
 */
@Suppress("TooManyFunctions")
class ModLabXposedServiceHandler(
    private val modulePackage: String,
    private val remoteStorage: ModuleRemoteStorage,
    private val backend: XposedServiceBackend,
) {
    fun getApiVersion(): Int = IXposedService.API_102

    fun getFrameworkName(): String = ModLabXposedServiceStub.FRAMEWORK_NAME

    fun getFrameworkVersion(): String = backend.frameworkVersion

    fun getFrameworkVersionCode(): Long = backend.frameworkVersionCode

    fun getFrameworkProperties(): Long = backend.getFrameworkProperties(modulePackage)

    fun getScope(): List<String> = backend.getScope(modulePackage)

    fun requestScope(packages: List<String>?, callback: IXposedScopeCallback?) {
        val requested = packages?.filter { it.isNotBlank() }?.distinct().orEmpty()
        when (val result = backend.requestScope(modulePackage, requested)) {
            is AppResult.Success -> runCatching { callback?.onScopeRequestApproved(result.data) }
            is AppResult.Failure -> runCatching { callback?.onScopeRequestFailed(result.error.message) }
        }
    }

    fun removeScope(packages: List<String>?) {
        val toRemove = packages?.filter { it.isNotBlank() }?.distinct().orEmpty()
        if (toRemove.isNotEmpty()) {
            backend.removeScope(modulePackage, toRemove)
        }
    }

    fun getRunningTargets(): List<HookedProcess> = backend.getRunningTargets(modulePackage)

    fun hotReloadModule(callback: IHotReloadCallback?) {
        runCatching {
            callback?.onHotReloadResult(
                IXposedService.HOT_RELOAD_UNSUPPORTED,
                "Hot reload is not supported in ModLab Sandbox",
            )
        }
    }

    fun requestRemotePreferences(group: String?): Bundle {
        val snapshot = remoteStorage.snapshotMap(group.orEmpty())
        return Bundle().apply {
            putSerializable(ModLabXposedServiceStub.KEY_PREFS_MAP, snapshot)
        }
    }

    @Suppress("DEPRECATION", "UNCHECKED_CAST")
    fun updateRemotePreferences(group: String?, bundle: Bundle?) {
        if (bundle == null) return
        val clearAll = bundle.getBoolean(ModLabXposedServiceStub.KEY_PREFS_CLEAR, false)
        val deletedKeys = (bundle.getSerializable(ModLabXposedServiceStub.KEY_PREFS_DELETE) as? Set<*>)
            ?.filterIsInstance<String>()
            ?.toSet()
            .orEmpty()
        val putValues = (bundle.getSerializable(ModLabXposedServiceStub.KEY_PREFS_PUT) as? Map<*, *>)
            ?.entries
            ?.mapNotNull { (k, v) -> (k as? String)?.let { it to v } }
            ?.toMap()
            .orEmpty()
        remoteStorage.applyPreferencesUpdate(
            group = group.orEmpty(),
            clearAll = clearAll,
            deletedKeys = deletedKeys,
            putValues = putValues,
        )
    }

    fun deleteRemotePreferences(group: String?) {
        remoteStorage.deletePreferences(group.orEmpty())
    }

    fun listRemoteFiles(): Array<String> = remoteStorage.listFiles()

    fun openRemoteFile(name: String?): ParcelFileDescriptor = remoteStorage.openFileReadWrite(name.orEmpty())

    fun deleteRemoteFile(name: String?): Boolean = remoteStorage.deleteFile(name.orEmpty())
}

/**
 * Generic `io.github.libxposed.service.IXposedService` (API 102) Binder implementation backed by
 * ModLab Sandbox's real scope persistence and shared [ModuleRemoteStorage].
 */
@Suppress("TooManyFunctions")
class ModLabXposedServiceStub(
    modulePackage: String,
    remoteStorage: ModuleRemoteStorage,
    backend: XposedServiceBackend,
) : IXposedService.Stub() {
    private val handler = ModLabXposedServiceHandler(modulePackage, remoteStorage, backend)

    override fun getApiVersion(): Int = handler.getApiVersion()

    override fun getFrameworkName(): String = handler.getFrameworkName()

    override fun getFrameworkVersion(): String = handler.getFrameworkVersion()

    override fun getFrameworkVersionCode(): Long = handler.getFrameworkVersionCode()

    override fun getFrameworkProperties(): Long = handler.getFrameworkProperties()

    override fun getScope(): List<String> = handler.getScope()

    override fun requestScope(packages: MutableList<String>?, callback: IXposedScopeCallback?) =
        handler.requestScope(packages, callback)

    override fun removeScope(packages: MutableList<String>?) = handler.removeScope(packages)

    override fun getRunningTargets(): List<HookedProcess> = handler.getRunningTargets()

    override fun hotReloadModule(targetId: Long, data: Bundle?, callback: IHotReloadCallback?) =
        handler.hotReloadModule(callback)

    override fun requestRemotePreferences(group: String?): Bundle = handler.requestRemotePreferences(group)

    override fun updateRemotePreferences(group: String?, bundle: Bundle?) =
        handler.updateRemotePreferences(group, bundle)

    override fun deleteRemotePreferences(group: String?) = handler.deleteRemotePreferences(group)

    override fun listRemoteFiles(): Array<String> = handler.listRemoteFiles()

    override fun openRemoteFile(name: String?): ParcelFileDescriptor = handler.openRemoteFile(name)

    override fun deleteRemoteFile(name: String?): Boolean = handler.deleteRemoteFile(name)

    companion object {
        const val FRAMEWORK_NAME = "ModLab Sandbox"
        const val KEY_PREFS_MAP = "map"
        const val KEY_PREFS_CLEAR = "clear"
        const val KEY_PREFS_DELETE = "delete"
        const val KEY_PREFS_PUT = "put"
    }
}
