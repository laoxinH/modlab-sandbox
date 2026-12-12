package com.modlab.sandbox.engine.xposed

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.error.HookFailedError
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates libxposed API 102 [XposedInterface.Chain] interceptors per hooked [Executable].
 *
 * Interceptors execute in descending priority order (FIFO on ties) and support argument mutation,
 * short-circuit return replacement, [XposedInterface.ExceptionMode] fault isolation, and dynamic unhooking.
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

    fun totalHookedTargets(): Int = slots.size

    private fun getOrCreateSlot(target: Executable, modulePackage: String): HookSlot {
        slots[target]?.let { return it }
        synchronized(this) {
            slots[target]?.let { return it }
            val slot = HookSlot(target)
            val callback = HookSlot::class.java.getDeclaredMethod("onNativeCallback", Array<Any?>::class.java)
            when (val result = backend.hook(target, slot, callback)) {
                is AppResult.Success -> {
                    slot.backup = result.data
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

    private fun releaseSlotIfEmpty(target: Executable, slot: HookSlot) {
        if (slot.activeCount() > 0) return
        synchronized(this) {
            if (slot.activeCount() == 0 && slots[target] === slot) {
                slots.remove(target)
                val unhookResult = backend.unhook(target)
                if (unhookResult is AppResult.Failure) {
                    faultListener.onFault(
                        EngineError.Xposed(
                            modulePackage = "com.modlab.sandbox.engine.xposed",
                            code = unhookResult.error.code,
                            message = unhookResult.error.message,
                            cause = unhookResult.error.cause,
                            context = unhookResult.error.context,
                        ),
                    )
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
                slot.removeEntry(entry)
                releaseSlotIfEmpty(target, slot)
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
        internal fun invokeExecutable(executable: Executable, thisObject: Any?, args: Array<Any?>): Any? {
            executable.isAccessible = true
            return try {
                when (executable) {
                    is Method -> executable.invoke(thisObject, *args)
                    is Constructor<*> -> executable.newInstance(*args)
                    else -> throw HookFailedError("Unsupported executable type: ${executable.javaClass.name}")
                }
            } catch (ex: InvocationTargetException) {
                throw ex.targetException ?: ex
            }
        }
    }
}
