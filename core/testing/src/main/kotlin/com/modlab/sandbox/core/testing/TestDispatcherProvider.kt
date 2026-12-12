package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.common.DispatcherProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher

class TestDispatcherProvider(val testDispatcher: TestDispatcher = StandardTestDispatcher()) : DispatcherProvider {
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
    override val main: CoroutineDispatcher = testDispatcher

    companion object {
        fun unconfined(scheduler: TestCoroutineScheduler? = null): TestDispatcherProvider =
            TestDispatcherProvider(UnconfinedTestDispatcher(scheduler))
    }
}
