package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.error.ModLabError
import java.util.ArrayDeque

/**
 * Thread-safe error injection utility used by fake controllers to simulate
 * one-shot failures, per-operation errors, or global degraded states.
 */
class FakeErrorInjector<Op : Enum<Op>> {
    private val lock = Any()
    private val oneShotQueue = ArrayDeque<ModLabError>()
    private val operationErrors = mutableMapOf<Op, ModLabError>()
    private var globalError: ModLabError? = null

    fun failNext(error: ModLabError) = synchronized(lock) {
        oneShotQueue.addLast(error)
    }

    fun setOperationError(operation: Op, error: ModLabError?) = synchronized(lock) {
        if (error == null) {
            operationErrors.remove(operation)
        } else {
            operationErrors[operation] = error
        }
    }

    fun setGlobalError(error: ModLabError?) = synchronized(lock) {
        globalError = error
    }

    fun consumeError(operation: Op): ModLabError? = synchronized(lock) {
        oneShotQueue.pollFirst() ?: operationErrors[operation] ?: globalError
    }

    fun clear() = synchronized(lock) {
        oneShotQueue.clear()
        operationErrors.clear()
        globalError = null
    }
}
