package com.modlab.sandbox.engine.nativeio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IoPathMatcherTest {
    @Test
    fun `normalizePath collapses duplicate slashes and resolves dot segments`() {
        assertEquals("/", IoPathMatcher.normalizePath("/"))
        assertEquals("/", IoPathMatcher.normalizePath("////"))
        assertEquals("/", IoPathMatcher.normalizePath("/../../.."))
        assertEquals(
            "/data/user/0/com.target/files/a.db",
            IoPathMatcher.normalizePath("///data//user///0/./com.target/cache/../files//a.db/"),
        )
        assertEquals(
            "/data/data/com.other/file",
            IoPathMatcher.normalizePath("/data/data/com.target/../com.other/file"),
        )
        assertEquals("relative/file.txt", IoPathMatcher.normalizePath("relative/file.txt"))
    }

    @Test
    fun `longest prefix rule wins regardless of insertion order`() {
        val snapshot = IoRuleSnapshot(
            rules = listOf(
                IoRedirectRule("/data/data/com.demo", "/sandbox/user/0/com.demo"),
                IoRedirectRule("/data/data/com.demo/lib", "/sandbox/app/com.demo/lib/arm64"),
                IoRedirectRule("/data/data/com.demo/lib/plugins", "/sandbox/plugins/com.demo"),
            ),
            sandboxRoots = setOf("/sandbox"),
        )
        val matcher = IoPathMatcher(snapshot)

        assertEquals(
            "/sandbox/user/0/com.demo/shared_prefs/app.xml",
            matcher.resolve("/data/data/com.demo//shared_prefs/app.xml"),
        )
        assertEquals(
            "/sandbox/app/com.demo/lib/arm64/libgame.so",
            matcher.resolve("/data/data/com.demo/lib/libgame.so"),
        )
        assertEquals(
            "/sandbox/plugins/com.demo/mod.so",
            matcher.resolve("/data/data/com.demo/lib/plugins/mod.so"),
        )
    }

    @Test
    fun `prefix matching enforces slash segment boundary`() {
        val matcher = IoPathMatcher(
            IoRuleSnapshot(
                rules = listOf(IoRedirectRule("/data/data/com.foo", "/sandbox/com.foo")),
            ),
        )

        assertEquals("/sandbox/com.foo", matcher.resolve("/data/data/com.foo"))
        assertEquals("/sandbox/com.foo/files/x", matcher.resolve("/data/data/com.foo/files/x"))
        assertFalse(matcher.isRedirected("/data/data/com.foobar/files/x"))
        assertEquals("/data/data/com.foobar/files/x", matcher.resolve("/data/data/com.foobar/files/x"))
    }

    @Test
    fun `anti recursion prevents redirecting already redirected sandbox paths`() {
        val matcher = IoPathMatcher(
            IoRuleSnapshot(
                rules = listOf(
                    IoRedirectRule("/data/user/0", "/data/user/0/com.modlab.sandbox/sandbox/0/root"),
                    IoRedirectRule(
                        "/data/user/0/com.target",
                        "/data/user/0/com.modlab.sandbox/sandbox/0/com.target",
                    ),
                ),
                sandboxRoots = setOf("/data/user/0/com.modlab.sandbox/sandbox"),
            ),
        )

        val firstPass = matcher.resolve("/data/user/0/com.target/files/data.bin")
        assertEquals("/data/user/0/com.modlab.sandbox/sandbox/0/com.target/files/data.bin", firstPass)

        val secondPass = matcher.match(firstPass)
        assertFalse(secondPass.redirected)
        assertNull(secondPass.matchedRule)
        assertEquals(firstPass, secondPass.resolvedPath)

        val sandboxInternal = "/data/user/0/com.modlab.sandbox/sandbox/meta/state.json"
        assertFalse(matcher.isRedirected(sandboxInternal))
        assertEquals(sandboxInternal, matcher.resolve(sandboxInternal))
    }

    @Test
    fun `exempt prefixes bypass redirection and relative paths stay untouched`() {
        val matcher = IoPathMatcher(
            IoRuleSnapshot(
                rules = listOf(IoRedirectRule("/sdcard", "/sandbox/external/0")),
                exemptPrefixes = setOf("/sdcard/Pictures", "/sdcard/DCIM/"),
            ),
        )

        assertEquals("/sandbox/external/0/Download/a.apk", matcher.resolve("/sdcard/Download/a.apk"))
        assertFalse(matcher.isRedirected("/sdcard/Pictures/photo.jpg"))
        assertFalse(matcher.isRedirected("/sdcard//DCIM/Camera/img.jpg"))
        assertFalse(matcher.isRedirected("relative/path.txt"))
        assertEquals("relative/path.txt", matcher.resolve("relative/path.txt"))
    }

    @Test
    fun `duplicate source rules use last write wins and ignore self mappings`() {
        val matcher = IoPathMatcher(
            IoRuleSnapshot(
                rules = listOf(
                    IoRedirectRule("/data/data/com.app/", "/sandbox/old"),
                    IoRedirectRule("/data//data/com.app", "/sandbox/new/"),
                    IoRedirectRule("/etc/hosts", "/etc//hosts"),
                ),
            ),
        )

        assertEquals(1, matcher.normalizedRules.size)
        val result = matcher.match("/data/data/com.app/cache/1")
        assertTrue(result.redirected)
        assertEquals("/sandbox/new/cache/1", result.resolvedPath)
        assertEquals(IoRedirectRule("/data/data/com.app", "/sandbox/new"), result.matchedRule)
    }

    @Test
    fun `dot dot traversal out of guest package does not wrongly match guest rule`() {
        val matcher = IoPathMatcher(
            IoRuleSnapshot(
                rules = listOf(IoRedirectRule("/data/data/com.guest", "/sandbox/guest")),
            ),
        )

        val escaped = "/data/data/com.guest/../com.host/files/secret"
        assertFalse(matcher.isRedirected(escaped))
        assertEquals(escaped, matcher.resolve(escaped))
    }
}
