package com.modlab.sandbox.core.error

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ModLabErrorTest {
    @Test
    fun `map transforms success payload and preserves failure`() {
        val success = AppResult.Success(2).map { it * 10 }
        assertEquals(AppResult.Success(20), success)

        val failure: AppResult<Int> = AppResult.Failure(
            EngineError.Binder(serviceName = "activity", methodName = "startActivity", message = "hook failed"),
        )
        assertEquals(failure, failure.map { it * 10 })
    }

    @Test
    fun `runCatchingResult rethrows CancellationException`() {
        assertThrows(CancellationException::class.java) {
            runCatchingResult { throw CancellationException("cancelled") }
        }
    }

    @Test
    fun `runCatchingResult converts standard exception to failure`() {
        val result = runCatchingResult { error("boom") }
        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        assertEquals("APP_UNEXP_001", failure.error.code)
    }
}
