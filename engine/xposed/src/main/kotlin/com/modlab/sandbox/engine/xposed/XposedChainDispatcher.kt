package com.modlab.sandbox.engine.xposed

import android.os.Build
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.error.HookFailedError
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates libxposed API 102 [XposedInterface.Chain] interceptors per hooked [Executable].
 *
 * Interceptors execute in descending priority order (FIFO on ties) and support argument mutation,
 * short-circuit return replacement, [XposedInterface.ExceptionMode] fault isolation, and logical
 * dynamic unhooking (retaining the underlying ART [HookSlot] and passing through directly to
 * `backup` when no interceptors remain, avoiding unsafe runtime `lsplant::UnHook` calls).
 */
class XposedChainDispatcher(
    private val backend: ArtHookBackend,
    private val faultListener: XposedFaultListener = XposedFaultListener { },
) {
    private val sequenceGenerator = AtomicLong(0L)
    private val slots = ConcurrentHashMap<Executable, HookSlot>()

    internal fun registerHook(
        target: Executable,
        spec: HookRegistrationSpec,
        hooker: XposedInterface.Hooker,
    ): XposedInterface.HookHandle {
        val slot = getOrCreateSlot(target, spec.modulePackage)
        val entry = HookChainEntry(
            id = spec.id,
            modulePackage = spec.modulePackage,
            priority = spec.priority,
            exceptionMode = spec.exceptionMode,
            sequence = sequenceGenerator.incrementAndGet(),
            initialHooker = hooker,
        )
        slot.addEntry(entry)
        return ManagedHookHandle(target, slot, entry)
    }

    internal fun invokeOriginal(target: Executable, thisObject: Any?, args: Array<Any?>): Any? {
        val backup = slots[target]?.backup ?: target
        return invokeExecutable(backup, thisObject, args)
    }

    internal fun invokeChain(target: Executable, thisObject: Any?, args: Array<Any?>, maxPriority: Int): Any? {
        val slot = slots[target] ?: return invokeExecutable(target, thisObject, args)
        val filtered = slot.snapshotEntries().filter { it.priority <= maxPriority }
        return executeChain(target, slot.backup, filtered, thisObject, args)
    }

    fun activeHookCount(target: Executable): Int = slots[target]?.activeCount() ?: 0

    fun totalHookedTargets(): Int = slots.values.count { it.activeCount() > 0 }

    private fun getOrCreateSlot(target: Executable, modulePackage: String): HookSlot {
        slots[target]?.let { return it }
        synchronized(this) {
            slots[target]?.let { return it }
            val slot = HookSlot(target)
            val callback = HookSlot::class.java.getDeclaredMethod("onNativeCallback", Array<Any?>::class.java)
            when (val result = backend.hook(target, slot, callback)) {
                is AppResult.Success -> {
                    slot.backup = result.data
                    backupTargets[result.data] = target
                    XposedNativeBridge.syncBackupMetadata(result.data, target)
                    slots[target] = slot
                    return slot
                }

                is AppResult.Failure -> {
                    val err = EngineError.Xposed(
                        modulePackage = modulePackage,
                        code = result.error.code,
                        message = result.error.message,
                        cause = result.error.cause,
                        context = result.error.context,
                    )
                    faultListener.onFault(err)
                    throw HookFailedError(err.message, err.cause)
                }
            }
        }
    }

    private fun executeChain(
        target: Executable,
        backup: Executable,
        entries: List<HookChainEntry>,
        thisObject: Any?,
        args: Array<Any?>,
    ): Any? {
        val step = ChainStep(
            target = target,
            backup = backup,
            entries = entries,
            index = 0,
            currentThis = thisObject,
            currentArgs = args,
        )
        return step.dispatchCurrent()
    }

    /**
     * Public callback receiver invoked by LSPlant's dynamically generated `ModLabLspHooker_` bridge
     * class across classloader/package boundaries (must stay public to prevent `IllegalAccessError`).
     */
    inner class HookSlot(private val target: Executable) {
        @Volatile
        lateinit var backup: Executable

        private val entries = CopyOnWriteArrayList<HookChainEntry>()

        internal fun addEntry(entry: HookChainEntry) {
            synchronized(this) {
                val sorted = (entries + entry).sorted()
                entries.clear()
                entries.addAll(sorted)
            }
        }

        internal fun removeEntry(entry: HookChainEntry) {
            synchronized(this) {
                entries.remove(entry)
            }
        }

        internal fun snapshotEntries(): List<HookChainEntry> = entries.toList()

        fun activeCount(): Int = entries.size

        @Suppress("unused")
        fun onNativeCallback(rawArgs: Array<Any?>): Any? {
            val isStatic = target is Method && Modifier.isStatic(target.modifiers)
            val thisObj = if (isStatic || rawArgs.isEmpty()) null else rawArgs[0]
            val callArgs = if (isStatic) rawArgs else rawArgs.copyOfRange(1, rawArgs.size)
            if (entries.isEmpty() || XposedInternalBypass.isBypassed()) {
                return invokeExecutable(backup, thisObj, callArgs)
            }
            return executeChain(target, backup, snapshotEntries(), thisObj, callArgs)
        }
    }

    private inner class ManagedHookHandle(
        private val target: Executable,
        private val slot: HookSlot,
        private val entry: HookChainEntry,
    ) : XposedInterface.HookHandle {
        override fun getExecutable(): Executable = target

        override fun getId(): String? = entry.id

        override fun unhook() {
            if (entry.hookerRef.getAndSet(null) != null) {
                // Logical detach only: keep the ART HookSlot installed so empty chains pass
                // straight through to `backup` without invoking lsplant::UnHook (which calls
                // JNI FromReflectedMethod(backup) and can crash ART under JniIdType::kIndices).
                slot.removeEntry(entry)
            }
        }

        override fun replaceHook(hooker: XposedInterface.Hooker): XposedInterface.HookHandle {
            val previous = entry.hookerRef.get()
                ?: throw HookFailedError("Cannot replace hook on an already unhooked handle")
            if (!entry.hookerRef.compareAndSet(previous, hooker)) {
                throw HookFailedError("Hook handle was modified concurrently")
            }
            return this
        }
    }

    private inner class ChainStep(
        private val target: Executable,
        private val backup: Executable,
        private val entries: List<HookChainEntry>,
        private val index: Int,
        private val currentThis: Any?,
        private val currentArgs: Array<Any?>,
    ) : XposedInterface.Chain {
        private var proceeded = false
        private var proceedResult: Any? = null
        private var proceedThrowable: Throwable? = null

        fun dispatchCurrent(): Any? {
            if (index >= entries.size) {
                return invokeExecutable(backup, currentThis, currentArgs)
            }
            val entry = entries[index]
            val hooker = entry.hookerRef.get() ?: return advance(currentThis, currentArgs)
            return invokeWithIsolation(entry, hooker)
        }

        @Suppress("TooGenericExceptionCaught")
        private fun invokeWithIsolation(entry: HookChainEntry, hooker: XposedInterface.Hooker): Any? = try {
            hooker.intercept(this)
        } catch (t: Throwable) {
            handleHookerThrowable(entry, t)
        }

        private fun handleHookerThrowable(entry: HookChainEntry, thrown: Throwable): Any? {
            val isDownstreamException = proceeded && thrown === proceedThrowable
            if (isDownstreamException || entry.exceptionMode == XposedInterface.ExceptionMode.PASSTHROUGH) {
                throw thrown
            }
            faultListener.onFault(
                EngineError.Xposed(
                    modulePackage = entry.modulePackage,
                    code = "ENG_XP_HOOKER_FAULT",
                    message = "Isolated hooker fault in ${entry.modulePackage} for ${target.name}: ${thrown.message}",
                    cause = thrown,
                    context = mapOf(
                        "target" to "${target.declaringClass.name}#${target.name}",
                        "exceptionMode" to entry.exceptionMode.name,
                    ),
                ),
            )
            return when {
                !proceeded -> advance(currentThis, currentArgs)
                proceedThrowable != null -> throw requireNotNull(proceedThrowable)
                else -> proceedResult
            }
        }

        override fun getExecutable(): Executable = target

        override fun getThisObject(): Any? = currentThis

        override fun getArgs(): List<Any?> = Collections.unmodifiableList(currentArgs.asList())

        override fun getArg(index: Int): Any? = currentArgs[index]

        override fun proceed(): Any? = advance(currentThis, currentArgs)

        override fun proceed(args: Array<Any?>): Any? = advance(currentThis, args)

        override fun proceedWith(thisObject: Any): Any? = advance(thisObject, currentArgs)

        override fun proceedWith(thisObject: Any, args: Array<Any?>): Any? = advance(thisObject, args)

        @Suppress("TooGenericExceptionCaught")
        private fun advance(nextThis: Any?, nextArgs: Array<Any?>): Any? {
            proceeded = true
            proceedThrowable = null
            return try {
                val nextStep = ChainStep(target, backup, entries, index + 1, nextThis, nextArgs)
                val result = nextStep.dispatchCurrent()
                proceedResult = result
                result
            } catch (t: Throwable) {
                proceedThrowable = t
                throw t
            }
        }
    }

    companion object {
        // Backup Method mirrors keep the target's declaring class/name/signature (LSPlant copies
        // the target ArtMethod into the backup), so they cannot be told apart by metadata. Key
        // the handle cache by object identity instead: mirrors from one generated class compare
        // equal by name/signature across targets.
        private val methodHandleCache = Collections.synchronizedMap(IdentityHashMap<Method, MethodHandle>())

        // LSPlant backup mirrors cannot be identified by Java metadata: the mirror's cached
        // `declaringClass`/`accessFlags` fields come from the generated hooker class (created
        // before the target ArtMethod is copied into the backup). Keep a side table from
        // backup mirror -> original hooked target so proceed can tell static/instance and the
        // real declaring class from the (valid) target mirror.
        private val backupTargets = Collections.synchronizedMap(IdentityHashMap<Executable, Executable>())

        private const val HANDLE_KIND_INVOKE_DIRECT = 2
        private const val HANDLE_KIND_INVOKE_STATIC = 3

        internal fun invokeExecutable(executable: Executable, thisObject: Any?, args: Array<Any?>): Any? {
            executable.isAccessible = true
            return try {
                when (executable) {
                    is Method -> invokeMethodExecutable(executable, thisObject, args)
                    is Constructor<*> -> executable.newInstance(*args)
                    else -> throw HookFailedError("Unsupported executable type: ${executable.javaClass.name}")
                }
            } catch (ex: InvocationTargetException) {
                throw ex.targetException ?: ex
            }
        }

        private fun invokeMethodExecutable(method: Method, thisObject: Any?, args: Array<Any?>): Any? {
            // `java.lang.reflect.Method#invoke` itself is the one method legacy modules hook most
            // often. Its proceed must run the ORIGINAL native Method.invoke implementation
            // directly (native function pointer stored in the backup ArtMethod) with the caller's
            // original Method object: neither reflection nor a virtual MethodHandle on the backup
            // reaches the original body here — both re-enter the generated hook stub and recurse
            // until the stack overflows.
            invokeOriginalReflectInvoke(method, thisObject, args)?.let { return it.value }

            // Invoke through a MethodHandle instead of java.lang.reflect.Method.invoke.
            //
            // Legacy modules routinely hook `java.lang.reflect.Method.invoke` itself (e.g. to
            // fake reflection-based PackageManager lookups). If the framework proceeded through
            // `Method.invoke`, the module's hook would fire for the framework's own call, its
            // proceed would re-enter the backup of `Method.invoke` via reflection, and the cycle
            // repeats until the stack overflows.
            //
            // `Lookup.unreflect(m)` builds a handle directly from the Method mirror's ArtMethod
            // pointer (no name lookup, no `Method.invoke` call), which works for both real
            // methods and LSPlant backup mirrors. Reflection remains the fallback.
            if (Build.VERSION.SDK_INT >= 26) {
                val handled = invokeWithMethodHandle(method, thisObject, args)
                if (handled != null) {
                    return handled.value
                }
            }
            return method.invoke(thisObject, *args)
        }

        private class HandleOutcome(val value: Any?)

        private fun invokeOriginalReflectInvoke(
            method: Method,
            thisObject: Any?,
            args: Array<Any?>,
        ): HandleOutcome? {
            // Do NOT check `method.declaringClass` here: for an LSPlant backup mirror that Java
            // field is stale (it names the generated hooker class, not java.lang.reflect.Method).
            // The native-backed getters (name / returnType / parameterTypes) read the copied
            // ArtMethod metadata and are accurate for backup mirrors.
            if (method.name != "invoke" || method.parameterCount != 2) return null
            val parameterTypes = method.parameterTypes
            if (parameterTypes.size != 2) return null
            if (parameterTypes[0] != Any::class.java || parameterTypes[1] != Array<Any?>::class.java) return null
            if (method.returnType != Any::class.java) return null
            val methodObject = thisObject as? Method ?: return null
            if (args.size != 2) return null
            val invokeArgs = if (args[1] == null) null else args[1] as? Array<Any?> ?: return null
            val result = XposedNativeBridge.invokeOriginalReflectMethod(
                method,
                methodObject,
                args[0],
                invokeArgs,
            )
            if (result === XposedNativeBridge.NOT_HANDLED) return null
            return HandleOutcome(result)
        }

        private fun buildDirectHandle(method: Method, target: Executable?): MethodHandle? {
            if (Build.VERSION.SDK_INT < 26) return null
            val hookedTarget = target as? Method ?: return null
            return runCatching {
                val isStatic = Modifier.isStatic(hookedTarget.modifiers)
                val returnType = method.returnType
                val parameterTypes = method.parameterTypes
                val handleType = if (isStatic) {
                    MethodType.methodType(returnType, parameterTypes)
                } else {
                    MethodType.methodType(returnType, arrayOf<Class<*>>(hookedTarget.declaringClass, *parameterTypes))
                }
                val kind = if (isStatic) HANDLE_KIND_INVOKE_STATIC else HANDLE_KIND_INVOKE_DIRECT
                XposedNativeBridge.createDirectHandle(method, handleType, kind)
            }.getOrNull()
        }

        private fun invokeWithMethodHandle(method: Method, thisObject: Any?, args: Array<Any?>): HandleOutcome? {
            val handle = methodHandleCache[method]
                ?: buildDirectHandle(method, backupTargets[method])?.also { methodHandleCache[method] = it }
                ?: runCatching { MethodHandles.lookup().unreflect(method) }.getOrNull()?.also {
                    methodHandleCache[method] = it
                }
                ?: return null
            val handleParams = handle.type().parameterCount()
            val invokeArgs: Array<Any?> = when {
                thisObject != null && handleParams == args.size + 1 -> arrayOf(thisObject, *args)
                thisObject == null && handleParams == args.size -> args
                else -> return null
            }
            return try {
                HandleOutcome(handle.invokeWithArguments(*invokeArgs))
            } catch (t: InvocationTargetException) {
                throw t
            } catch (t: Throwable) {
                throw InvocationTargetException(t)
            }
        }
    }
}
