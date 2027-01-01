package com.modlab.sandbox.engine.xposed

import android.util.Log
import com.modlab.sandbox.core.model.VirtualApp
import de.robv.android.xposed.LegacyInvoker
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_InitPackageResources
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.lang.reflect.Executable
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tracks manually registered legacy package/resource callbacks per owning module so callbacks fire
 * once per module without duplicate cross-module dispatch and detach cleanly on module unload.
 */
internal class LegacyCallbackRegistry {
    private val loadPackageByModule = ConcurrentHashMap<String, CopyOnWriteArrayList<XC_LoadPackage>>()
    private val resourceByModule = ConcurrentHashMap<String, CopyOnWriteArrayList<XC_InitPackageResources>>()

    fun updateLoadPackage(modulePkg: String, callback: XC_LoadPackage, add: Boolean) {
        if (add) {
            val list = loadPackageByModule.computeIfAbsent(modulePkg) { CopyOnWriteArrayList() }
            if (list.none { it === callback }) list.add(callback)
        } else {
            loadPackageByModule.values.forEach { list -> list.removeIf { it === callback } }
        }
    }

    fun updateInitPackageResources(modulePkg: String, callback: XC_InitPackageResources, add: Boolean) {
        if (add) {
            val list = resourceByModule.computeIfAbsent(modulePkg) { CopyOnWriteArrayList() }
            if (list.none { it === callback }) list.add(callback)
        } else {
            resourceByModule.values.forEach { list -> list.removeIf { it === callback } }
        }
    }

    fun loadPackageCallbacksFor(modulePkg: String): List<XC_LoadPackage> =
        loadPackageByModule[modulePkg]?.sorted().orEmpty()

    fun resourceCallbacksFor(modulePkg: String): List<XC_InitPackageResources> =
        resourceByModule[modulePkg]?.sorted().orEmpty()

    fun removeAllForModule(modulePkg: String): Pair<List<XC_LoadPackage>, List<XC_InitPackageResources>> {
        val removedLoadPkg = loadPackageByModule.remove(modulePkg).orEmpty()
        val removedResources = resourceByModule.remove(modulePkg).orEmpty()
        return removedLoadPkg to removedResources
    }

    fun allModulePackages(): Set<String> = loadPackageByModule.keys.toSet() + resourceByModule.keys.toSet()
}

/**
 * Runtime bridge enabling legacy Xposed API (82–93) modules to execute atop ModLab Sandbox's
 * LSPlant + [XposedChainDispatcher] engine with full [XposedInternalBypass] and lifecycle cleanup.
 */
object LegacyXposedRuntime {
    const val DEFAULT_MODULE_PACKAGE = "legacy.xposed"

    private val currentModule = ThreadLocal<String>()

    @Volatile
    private var dispatcherRef: XposedChainDispatcher? = null

    @Volatile
    private var logSinkRef: ModuleAwareXposedLogSink = ModuleAwareXposedLogSink.NO_OP

    @Volatile
    private var activeSandboxRoot: String = ""

    @Volatile
    private var activeUserId: Int = VirtualApp.DEFAULT_USER_ID

    private val registeredHooks = ConcurrentHashMap<Member, CopyOnWriteArrayList<HookRecord>>()
    private val moduleHooks = ConcurrentHashMap<String, CopyOnWriteArrayList<XposedInterface.HookHandle>>()
    internal val callbackRegistry = LegacyCallbackRegistry()

    private data class HookRecord(
        val modulePkg: String,
        val callback: XC_MethodHook,
        val handle: XposedInterface.HookHandle,
    )

    fun bind(
        dispatcher: XposedChainDispatcher,
        logSink: ModuleAwareXposedLogSink,
        sandboxRoot: String = activeSandboxRoot,
        userId: Int = activeUserId,
    ) {
        dispatcherRef = dispatcher
        logSinkRef = logSink
        if (sandboxRoot.isNotBlank()) {
            activeSandboxRoot = sandboxRoot
            activeUserId = userId
        }
    }

    fun <T> runInModuleContext(modulePkg: String, block: () -> T): T {
        val previous = currentModule.get()
        currentModule.set(modulePkg)
        return try {
            block()
        } finally {
            if (previous == null) currentModule.remove() else currentModule.set(previous)
        }
    }

    fun currentModulePackage(): String = currentModule.get() ?: DEFAULT_MODULE_PACKAGE

    internal fun trackedHookHandleCount(modulePkg: String): Int = moduleHooks[modulePkg]?.size ?: 0

    fun log(message: String?) {
        logSinkRef.log(currentModulePackage(), Log.INFO, "Xposed", message ?: "null", null)
    }

    fun logThrowable(throwable: Throwable?) {
        if (throwable == null) return
        logSinkRef.log(currentModulePackage(), Log.ERROR, "Xposed", throwable.toString(), throwable)
    }

    @Suppress("TooGenericExceptionCaught")
    fun hookMethod(member: Member, callback: XC_MethodHook): Boolean {
        val executable = member as? Executable
        val dispatcher = dispatcherRef
        return when {
            executable == null -> {
                logThrowable(IllegalArgumentException("Only methods and constructors can be hooked: $member"))
                false
            }

            dispatcher == null -> {
                logThrowable(IllegalStateException("Legacy Xposed runtime is not bound to an engine"))
                false
            }

            else -> registerHookInternal(dispatcher, executable, callback)
        }
    }

    fun unhookMethod(member: Member, callback: XC_MethodHook) {
        val records = registeredHooks[member] ?: return
        val targets = records.filter { it.callback === callback }
        for (record in targets) {
            runCatching { record.handle.unhook() }
            records.remove(record)
            moduleHooks[record.modulePkg]?.let { handles ->
                handles.removeIf { it === record.handle }
                if (handles.isEmpty()) moduleHooks.remove(record.modulePkg, handles)
            }
        }
        if (records.isEmpty()) {
            registeredHooks.remove(member, records)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun invokeOriginalMethod(member: Member, thisObject: Any?, args: Array<Any?>?): Any? {
        val target = member as? Executable
            ?: throw IllegalArgumentException("method must be of type Method or Constructor")
        val safeArgs = args ?: emptyArray()
        val dispatcher = dispatcherRef
        return try {
            if (dispatcher != null) {
                dispatcher.invokeOriginal(target, thisObject, safeArgs)
            } else {
                XposedChainDispatcher.invokeExecutable(target, thisObject, safeArgs)
            }
        } catch (t: Throwable) {
            throw (t as? InvocationTargetException) ?: InvocationTargetException(t)
        }
    }

    fun updateLoadPackageCallback(callback: XC_LoadPackage, add: Boolean) {
        callbackRegistry.updateLoadPackage(currentModulePackage(), callback, add)
    }

    fun updateInitPackageResourcesCallback(callback: XC_InitPackageResources, add: Boolean) {
        callbackRegistry.updateInitPackageResources(currentModulePackage(), callback, add)
    }

    /**
     * Resolves a readable SharedPreferences XML path for [packageName]/[prefFileName], checking
     * sandbox same-UID storage directories (`SANDBOX_SAME_UID`) before standard `/data/data/`.
     */
    fun resolveSharedPrefsFile(packageName: String?, prefFileName: String?): File {
        val safePkg = packageName?.trim().orEmpty()
        val safePref = prefFileName?.trim().orEmpty()
        val candidates = buildSharedPrefsCandidates(safePkg, safePref)
        val readable = candidates.firstOrNull { it.isFile && it.canRead() }
        return readable ?: resolvePreferredFallbackFile(safePkg, safePref)
    }

    /**
     * Resolves an explicit [File] passed to `XSharedPreferences(File)`. If it is already readable,
     * returns it directly; otherwise, if it targets a standard Android `/data/.../shared_prefs/`
     * location, falls back to the sandbox `SANDBOX_SAME_UID` path when available.
     */
    fun resolveExplicitSharedPrefsFile(explicitFile: File?): File? {
        if (explicitFile == null || (explicitFile.isFile && explicitFile.canRead())) {
            return explicitFile
        }
        val match = ANDROID_PREFS_PATH_REGEX.matchEntire(explicitFile.path.replace('\\', '/')) ?: return explicitFile
        val resolved = resolveSharedPrefsFile(match.groupValues[1], match.groupValues[2])
        return if (resolved.isFile && resolved.canRead()) resolved else explicitFile
    }

    fun detachModule(modulePkg: String) {
        val handles = moduleHooks.remove(modulePkg).orEmpty()
        for (handle in handles) {
            runCatching { handle.unhook() }
        }
        val iter = registeredHooks.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            entry.value.removeAll { record -> handles.any { it === record.handle } }
            if (entry.value.isEmpty()) iter.remove()
        }
        val (removedLoadPkg, removedRes) = callbackRegistry.removeAllForModule(modulePkg)
        XposedBridge.removeCallbacksForDetach(removedLoadPkg, removedRes)
    }

    fun detachAll() {
        val allModules = (moduleHooks.keys + callbackRegistry.allModulePackages() + DEFAULT_MODULE_PACKAGE).distinct()
        allModules.forEach { detachModule(it) }
        activeSandboxRoot = ""
        activeUserId = VirtualApp.DEFAULT_USER_ID
    }

    @Suppress("TooGenericExceptionCaught")
    private fun registerHookInternal(
        dispatcher: XposedChainDispatcher,
        executable: Executable,
        callback: XC_MethodHook,
    ): Boolean {
        val modulePkg = currentModulePackage()
        val hooker = LegacyHooker(executable, callback, modulePkg)
        val spec = HookRegistrationSpec(
            modulePackage = modulePkg,
            priority = callback.priority,
            exceptionMode = XposedInterface.ExceptionMode.PASSTHROUGH,
            id = null,
        )
        return try {
            val handle = dispatcher.registerHook(executable, spec, hooker)
            registeredHooks
                .computeIfAbsent(executable) { CopyOnWriteArrayList() }
                .add(HookRecord(modulePkg, callback, handle))
            moduleHooks.computeIfAbsent(modulePkg) { CopyOnWriteArrayList() }.add(handle)
            true
        } catch (t: Throwable) {
            logThrowable(t)
            false
        }
    }

    private fun buildSharedPrefsCandidates(packageName: String, prefFileName: String): List<File> {
        if (packageName.isEmpty() || prefFileName.isEmpty()) return emptyList()
        val fileName = "$prefFileName.xml"
        val root = activeSandboxRoot.trimEnd('/', '\\')
        val candidates = mutableListOf<File>()
        if (root.isNotEmpty()) {
            val uid = activeUserId
            candidates += File("$root/users/$uid/data/$packageName/shared_prefs/$fileName")
            if (uid != VirtualApp.DEFAULT_USER_ID) {
                candidates += File("$root/users/${VirtualApp.DEFAULT_USER_ID}/data/$packageName/shared_prefs/$fileName")
            }
            candidates += File("$root/users/$uid/data_de/$packageName/shared_prefs/$fileName")
            if (uid != VirtualApp.DEFAULT_USER_ID) {
                candidates += File(
                    "$root/users/${VirtualApp.DEFAULT_USER_ID}/data_de/$packageName/shared_prefs/$fileName",
                )
            }
        }
        candidates += File("/data/user/0/$packageName/shared_prefs/$fileName")
        candidates += File("/data/data/$packageName/shared_prefs/$fileName")
        return candidates
    }

    private fun resolvePreferredFallbackFile(packageName: String, prefFileName: String): File {
        val root = activeSandboxRoot.trimEnd('/', '\\')
        if (root.isNotEmpty() && packageName.isNotEmpty() && prefFileName.isNotEmpty()) {
            val userIds = if (activeUserId != VirtualApp.DEFAULT_USER_ID) {
                listOf(activeUserId, VirtualApp.DEFAULT_USER_ID)
            } else {
                listOf(VirtualApp.DEFAULT_USER_ID)
            }
            for (uid in userIds) {
                val sandboxDataDir = File("$root/users/$uid/data/$packageName")
                if (sandboxDataDir.isDirectory) {
                    return File(sandboxDataDir, "shared_prefs/$prefFileName.xml")
                }
            }
        }
        return File("/data/data/$packageName/shared_prefs/$prefFileName.xml")
    }

    private val ANDROID_PREFS_PATH_REGEX =
        Regex("""^/data/(?:data|user/\d+|user_de/\d+)/([^/]+)/shared_prefs/(.+)\.xml$""")

    private class LegacyHooker(
        private val target: Executable,
        private val callback: XC_MethodHook,
        private val modulePkg: String,
    ) : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? = runInModuleContext(modulePkg) {
            val param = LegacyInvoker.newParam().apply {
                method = target
                thisObject = chain.thisObject
                args = chain.args.toTypedArray()
            }
            invokeBefore(param)
            if (!LegacyInvoker.isReturnEarly(param)) {
                invokeDownstream(chain, param)
            }
            invokeAfter(param)
        }

        @Suppress("TooGenericExceptionCaught")
        private fun invokeBefore(param: XC_MethodHook.MethodHookParam) {
            try {
                LegacyInvoker.callBefore(callback, param)
            } catch (t: Throwable) {
                logThrowable(t)
                LegacyInvoker.resetAfterBeforeFailure(param)
            }
        }

        @Suppress("TooGenericExceptionCaught")
        private fun invokeDownstream(chain: XposedInterface.Chain, param: XC_MethodHook.MethodHookParam) {
            try {
                val safeArgs = param.args ?: emptyArray()
                val currentThis = param.thisObject
                val result = if (currentThis != null) {
                    chain.proceedWith(currentThis, safeArgs)
                } else {
                    chain.proceed(safeArgs)
                }
                LegacyInvoker.setResultFromProceed(param, result)
            } catch (t: Throwable) {
                LegacyInvoker.setThrowableFromProceed(param, t)
            }
        }

        @Suppress("TooGenericExceptionCaught")
        private fun invokeAfter(param: XC_MethodHook.MethodHookParam): Any? {
            val lastResult = param.result
            val lastThrowable = param.throwable
            try {
                LegacyInvoker.callAfter(callback, param)
            } catch (t: Throwable) {
                logThrowable(t)
                if (lastThrowable != null) {
                    LegacyInvoker.setThrowableFromProceed(param, lastThrowable)
                } else {
                    LegacyInvoker.setResultFromProceed(param, lastResult)
                }
            }
            param.throwable?.let { throw it }
            return param.result
        }
    }
}
