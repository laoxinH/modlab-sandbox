package com.modlab.sandbox.engine.xposed

import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.ParcelFileDescriptor
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModLabVersion
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.error.HookFailedError
import io.github.libxposed.service.IXposedService
import java.io.FileNotFoundException
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList

internal class ModuleHookRegistry {
    private val handles = CopyOnWriteArrayList<XposedInterface.HookHandle>()

    fun record(handle: XposedInterface.HookHandle) {
        handles.add(handle)
    }

    fun detachAll() {
        val snapshot = handles.toList()
        handles.clear()
        snapshot.forEach { handle -> handle.unhook() }
    }

    fun snapshot(): List<XposedInterface.HookHandle> = handles.toList()
}

/**
 * Per-module implementation of [XposedInterface] aligned with libxposed API 102 (`102.0.0`).
 */
class ModLabXposedInterface internal constructor(
    private val modulePackage: String,
    private val moduleAppInfo: ApplicationInfo,
    private val dispatcher: XposedChainDispatcher,
    private val backend: ArtHookBackend,
    private val logSink: ModuleAwareXposedLogSink = ModuleAwareXposedLogSink.NO_OP,
    private val remotePrefsProvider: ((String) -> SharedPreferences)? = null,
    private val remoteFilesLister: (() -> Array<String>)? = null,
    private val remoteFileOpener: ((String) -> ParcelFileDescriptor)? = null,
    private val frameworkProperties: Long = DEFAULT_FRAMEWORK_PROPERTIES,
    internal val hookRegistry: ModuleHookRegistry = ModuleHookRegistry(),
) : XposedInterface {
    private val fallbackPrefsCache = java.util.concurrent.ConcurrentHashMap<String, SharedPreferences>()

    constructor(
        modulePackage: String,
        moduleAppInfo: ApplicationInfo,
        dispatcher: XposedChainDispatcher,
        backend: ArtHookBackend,
        logSink: XposedLogSink,
        remotePrefsProvider: ((String) -> SharedPreferences)? = null,
    ) : this(
        modulePackage = modulePackage,
        moduleAppInfo = moduleAppInfo,
        dispatcher = dispatcher,
        backend = backend,
        logSink = ModuleAwareXposedLogSink.fromLegacy(logSink),
        remotePrefsProvider = remotePrefsProvider,
        remoteFilesLister = null,
        remoteFileOpener = null,
        frameworkProperties = DEFAULT_FRAMEWORK_PROPERTIES,
        hookRegistry = ModuleHookRegistry(),
    )

    constructor(
        modulePackage: String,
        moduleAppInfo: ApplicationInfo,
        dispatcher: XposedChainDispatcher,
        backend: ArtHookBackend,
        moduleLogSink: ModuleAwareXposedLogSink = ModuleAwareXposedLogSink.NO_OP,
        remotePrefsProvider: ((String) -> SharedPreferences)? = null,
        remoteFilesLister: (() -> Array<String>)? = null,
        remoteFileOpener: ((String) -> ParcelFileDescriptor)? = null,
        frameworkProperties: Long = DEFAULT_FRAMEWORK_PROPERTIES,
    ) : this(
        modulePackage = modulePackage,
        moduleAppInfo = moduleAppInfo,
        dispatcher = dispatcher,
        backend = backend,
        logSink = moduleLogSink,
        remotePrefsProvider = remotePrefsProvider,
        remoteFilesLister = remoteFilesLister,
        remoteFileOpener = remoteFileOpener,
        frameworkProperties = frameworkProperties,
        hookRegistry = ModuleHookRegistry(),
    )

    override fun getFrameworkName(): String = FRAMEWORK_NAME

    override fun getFrameworkVersion(): String = FRAMEWORK_VERSION

    override fun getFrameworkVersionCode(): Long = FRAMEWORK_VERSION_CODE

    override fun getFrameworkProperties(): Long = frameworkProperties

    override fun hook(origin: Executable): XposedInterface.HookBuilder = ModuleHookBuilder(origin)

    override fun hookClassInitializer(origin: Class<*>): XposedInterface.HookBuilder =
        throw HookFailedError("Class initializer hooking is not supported for ${origin.name}")

    override fun deoptimize(executable: Executable): Boolean = backend.deoptimize(executable) is AppResult.Success

    override fun getInvoker(method: Method): XposedInterface.Invoker<*, Method> = MethodInvokerImpl(method, dispatcher)

    override fun <T : Any?> getInvoker(constructor: Constructor<T>): XposedInterface.CtorInvoker<T> =
        CtorInvokerImpl(constructor, dispatcher)

    override fun log(priority: Int, tag: String?, msg: String) {
        logSink.log(modulePackage, priority, tag ?: modulePackage, msg, null)
    }

    override fun log(priority: Int, tag: String?, msg: String, tr: Throwable?) {
        logSink.log(modulePackage, priority, tag ?: modulePackage, msg, tr)
    }

    override fun getModuleApplicationInfo(): ApplicationInfo = moduleAppInfo

    override fun getRemotePreferences(group: String): SharedPreferences = remotePrefsProvider?.invoke(group)
        ?: fallbackPrefsCache.computeIfAbsent(group) { ModuleRemotePreferences() }

    override fun listRemoteFiles(): Array<String> = remoteFilesLister?.invoke() ?: emptyArray()

    override fun openRemoteFile(name: String): ParcelFileDescriptor = remoteFileOpener?.invoke(name)
        ?: throw FileNotFoundException("Remote file '$name' not found for module $modulePackage")

    private inner class ModuleHookBuilder(private val target: Executable) : XposedInterface.HookBuilder {
        private var priority: Int = XposedInterface.PRIORITY_DEFAULT
        private var exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.DEFAULT
        private var id: String? = null

        override fun setPriority(priority: Int): XposedInterface.HookBuilder {
            this.priority = priority
            return this
        }

        override fun setExceptionMode(mode: XposedInterface.ExceptionMode): XposedInterface.HookBuilder {
            this.exceptionMode = mode
            return this
        }

        override fun setId(id: String?): XposedInterface.HookBuilder {
            this.id = id
            return this
        }

        override fun intercept(hooker: XposedInterface.Hooker): XposedInterface.HookHandle {
            val spec = HookRegistrationSpec(
                modulePackage = modulePackage,
                priority = priority,
                exceptionMode = exceptionMode,
                id = id,
            )
            val handle = dispatcher.registerHook(target, spec, hooker)
            hookRegistry.record(handle)
            return handle
        }
    }

    companion object {
        const val FRAMEWORK_NAME = ModLabVersion.FRAMEWORK_NAME
        const val FRAMEWORK_VERSION = ModLabVersion.VERSION_NAME
        const val FRAMEWORK_VERSION_CODE = ModLabVersion.VERSION_CODE
        const val DEFAULT_FRAMEWORK_PROPERTIES = IXposedService.PROP_CAP_REMOTE

        fun resolveFrameworkProperties(advertiseSystemCapCompat: Boolean): Long = if (advertiseSystemCapCompat) {
            IXposedService.PROP_CAP_REMOTE or IXposedService.PROP_CAP_SYSTEM
        } else {
            DEFAULT_FRAMEWORK_PROPERTIES
        }
    }
}
