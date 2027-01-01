package com.modlab.sandbox.engine.xposed

import android.util.Log
import de.robv.android.xposed.LegacyInvoker
import de.robv.android.xposed.XC_MethodHook
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runtime bridge that lets legacy Xposed API (82-93) modules run on top of the LSPlant hook engine.
 *
 * Legacy modules call static `de.robv.android.xposed.XposedBridge` / `XposedHelpers` entry points;
 * this singleton forwards every hook registration into [XposedChainDispatcher] (the same ART-level
 * hook machinery used by libxposed API 100-102 modules) and adapts the intercept chain to the
 * legacy `beforeHookedMethod` / `afterHookedMethod` callback model.
 */
object LegacyXposedRuntime {
    const val DEFAULT_MODULE_PACKAGE = "legacy.xposed"

    private val currentModule = ThreadLocal<String>()

    @Volatile
    private var dispatcherRef: XposedChainDispatcher? = null

    @Volatile
    private var logSinkRef: ModuleAwareXposedLogSink = ModuleAwareXposedLogSink.NO_OP

    /** Member -> list of (callback, hook handle). */
    private val registeredHooks = ConcurrentHashMap<Member, CopyOnWriteArrayList<HookRecord>>()

    /** Module package -> hook handles registered while that module was active. */
    private val moduleHooks = ConcurrentHashMap<String, CopyOnWriteArrayList<XposedInterface.HookHandle>>()

    private data class HookRecord(val callback: XC_MethodHook, val handle: XposedInterface.HookHandle)

    fun bind(dispatcher: XposedChainDispatcher, logSink: ModuleAwareXposedLogSink) {
        dispatcherRef = dispatcher
        logSinkRef = logSink
    }

    /** Runs [block] with [modulePkg] as the current legacy module (for log/hook attribution). */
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

    fun log(message: String) {
        logSinkRef.log(currentModulePackage(), Log.INFO, "Xposed", message, null)
    }

    fun logThrowable(throwable: Throwable?) {
        if (throwable == null) return
        logSinkRef.log(currentModulePackage(), Log.ERROR, "Xposed", throwable.toString(), throwable)
    }

    /**
     * Registers [callback] for [member]. Must be called with the owning module package active via
     * [runInModuleContext]; failures are logged and never thrown to the legacy module.
     */
    @Suppress("TooGenericExceptionCaught", "UNUSED_PARAMETER")
    fun hookMethod(member: Member, callback: XC_MethodHook): Boolean {
        if (member !is Executable) {
            logThrowable(IllegalArgumentException("Only methods and constructors can be hooked: $member"))
            return false
        }
        val dispatcher = dispatcherRef ?: run {
            logThrowable(IllegalStateException("Legacy Xposed runtime is not bound to an engine"))
            return false
        }
        val modulePkg = currentModulePackage()
        val hooker = LegacyHooker(member, callback, modulePkg)
        val spec = HookRegistrationSpec(
            modulePackage = modulePkg,
            priority = callback.priority,
            exceptionMode = XposedInterface.ExceptionMode.PASSTHROUGH,
            id = null,
        )
        return try {
            val handle = dispatcher.registerHook(member, spec, hooker)
            registeredHooks.computeIfAbsent(member) { CopyOnWriteArrayList() }.add(HookRecord(callback, handle))
            moduleHooks.computeIfAbsent(modulePkg) { CopyOnWriteArrayList() }.add(handle)
            true
        } catch (t: Throwable) {
            logThrowable(t)
            false
        }
    }

    fun unhookMethod(member: Member, callback: XC_MethodHook) {
        val records = registeredHooks[member] ?: return
        val targets = records.filter { it.callback === callback }
        for (record in targets) {
            runCatching { record.handle.unhook() }
            records.remove(record)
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
            if (t is InvocationTargetException) throw t
            throw InvocationTargetException(t)
        }
    }

    /** Detaches every hook registered by [modulePkg]. */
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
    }

    fun detachAll() {
        moduleHooks.keys.toList().forEach { detachModule(it) }
    }

    private class LegacyHooker(
        private val target: Executable,
        private val callback: XC_MethodHook,
        private val modulePkg: String,
    ) : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? = runInModuleContext(modulePkg) {
            val param = LegacyInvoker.newParam()
            param.method = target
            param.thisObject = chain.thisObject
            param.args = chain.args.toTypedArray()

            // 1. beforeHookedMethod: exceptions are logged and reset (matches LSPosed's legacy Hooker)
            try {
                LegacyInvoker.callBefore(callback, param)
            } catch (t: Throwable) {
                logThrowable(t)
                LegacyInvoker.resetAfterBeforeFailure(param)
            }

            // 2. invoke the downstream chain unless the callback short-circuited. Use the
            // potentially replaced thisObject/args, like LSPosed's Chain.proceedWith.
            if (!LegacyInvoker.isReturnEarly(param)) {
                try {
                    val currentThis = param.thisObject
                    val result = if (currentThis != null) {
                        chain.proceedWith(currentThis, param.args)
                    } else {
                        chain.proceed(param.args)
                    }
                    LegacyInvoker.setResultFromProceed(param, result)
                } catch (t: Throwable) {
                    LegacyInvoker.setThrowableFromProceed(param, t)
                }
            }

            // 3. afterHookedMethod: exceptions are logged and the previous result restored
            val lastResult = param.result
            val lastThrowable = param.throwable
            try {
                LegacyInvoker.callAfter(callback, param)
                val pending = param.throwable
                if (pending != null) throw pending
                return@runInModuleContext param.result
            } catch (t: Throwable) {
                logThrowable(t)
                if (lastThrowable == null) return@runInModuleContext lastResult
                throw lastThrowable
            }
        }
    }
}
