package com.modlab.sandbox.engine.binder

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TypeBasedArgRewriterTest {
    @Test
    fun `rewritePackageNameArgs replaces guest package regardless of parameter index`() {
        val args = arrayOf<Any?>(1001, "com.example.guest", null, true, "com.example.guest")
        val count = TypeBasedArgRewriter.rewritePackageNameArgs(
            args = args,
            guestPackage = "com.example.guest",
            hostPackage = "com.modlab.sandbox",
        )

        assertEquals(2, count)
        assertArrayEquals(
            arrayOf<Any?>(1001, "com.modlab.sandbox", null, true, "com.modlab.sandbox"),
            args,
        )
    }
}
