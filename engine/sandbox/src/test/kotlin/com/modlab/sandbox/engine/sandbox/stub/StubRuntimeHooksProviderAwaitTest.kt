package com.modlab.sandbox.engine.sandbox.stub

import android.os.Bundle
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class StubRuntimeHooksProviderAwaitTest {
    @BeforeEach
    fun setUp() {
        StubRuntimeHooks.providerDispatcher = null
    }

    @AfterEach
    fun tearDown() {
        StubRuntimeHooks.providerDispatcher = null
    }

    @Test
    fun `awaitProviderDispatcher blocks background caller until providerDispatcher is assigned`() {
        val fakeDispatcher = mockk<StubContentProviderDispatcher>(relaxed = true)
        val executor = Executors.newSingleThreadExecutor()
        val workerStarted = CountDownLatch(1)
        val workerCompleted = AtomicBoolean(false)
        try {
            val startNanos = System.nanoTime()
            val future = executor.submit<StubContentProviderDispatcher?> {
                workerStarted.countDown()
                val resolved = StubRuntimeHooks.awaitProviderDispatcher(timeoutMs = 2_000L)
                workerCompleted.set(true)
                resolved
            }

            assertTrue(workerStarted.await(1L, TimeUnit.SECONDS))
            Thread.sleep(30L)
            assertFalse(workerCompleted.get())

            StubRuntimeHooks.providerDispatcher = fakeDispatcher

            val resolved = future.get(2L, TimeUnit.SECONDS)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
            assertSame(fakeDispatcher, resolved)
            assertTrue(elapsedMs < 1_500L, "Expected fast wakeup after assignment, took ${elapsedMs}ms")
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `awaitProviderDispatcher returns immediately when providerDispatcher is already set`() {
        val fakeDispatcher = mockk<StubContentProviderDispatcher>(relaxed = true)
        StubRuntimeHooks.providerDispatcher = fakeDispatcher

        val startNanos = System.nanoTime()
        val resolved = StubRuntimeHooks.awaitProviderDispatcher(timeoutMs = 2_000L)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertSame(fakeDispatcher, resolved)
        assertTrue(elapsedMs < 500L, "Expected immediate return on fast path, took ${elapsedMs}ms")
    }

    @Test
    fun `awaitProviderDispatcher returns null after timeout when providerDispatcher is never set`() {
        val startNanos = System.nanoTime()
        val resolved = StubRuntimeHooks.awaitProviderDispatcher(timeoutMs = 60L)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertNull(resolved)
        assertTrue(elapsedMs >= 30L, "Expected await to wait until timeout, took only ${elapsedMs}ms")
    }

    @Test
    fun `resetting providerDispatcher to null arms a fresh latch for subsequent callers`() {
        val firstDispatcher = mockk<StubContentProviderDispatcher>(relaxed = true)
        val secondDispatcher = mockk<StubContentProviderDispatcher>(relaxed = true)
        StubRuntimeHooks.providerDispatcher = firstDispatcher
        assertSame(firstDispatcher, StubRuntimeHooks.awaitProviderDispatcher(timeoutMs = 500L))

        StubRuntimeHooks.providerDispatcher = null
        val executor = Executors.newSingleThreadExecutor()
        val workerStarted = CountDownLatch(1)
        val workerCompleted = AtomicBoolean(false)
        try {
            val future = executor.submit<StubContentProviderDispatcher?> {
                workerStarted.countDown()
                val resolved = StubRuntimeHooks.awaitProviderDispatcher(timeoutMs = 2_000L)
                workerCompleted.set(true)
                resolved
            }

            assertTrue(workerStarted.await(1L, TimeUnit.SECONDS))
            Thread.sleep(30L)
            assertFalse(workerCompleted.get())

            StubRuntimeHooks.providerDispatcher = secondDispatcher
            assertSame(secondDispatcher, future.get(2L, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `StubContentProvider call awaits delayed providerDispatcher assignment`() {
        val expectedBundle = mockk<Bundle>()
        val fakeDispatcher = mockk<StubContentProviderDispatcher>(relaxed = true)
        every { fakeDispatcher.call(1, "com.example.guest", "ping", null, null) } returns expectedBundle
        val provider = StubContentProvider.P1()
        val executor = Executors.newSingleThreadExecutor()
        val workerStarted = CountDownLatch(1)
        try {
            val future = executor.submit<Bundle?> {
                workerStarted.countDown()
                provider.call("com.example.guest", "ping", null, null)
            }

            assertTrue(workerStarted.await(1L, TimeUnit.SECONDS))
            Thread.sleep(30L)
            StubRuntimeHooks.providerDispatcher = fakeDispatcher

            assertSame(expectedBundle, future.get(2L, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }
}
