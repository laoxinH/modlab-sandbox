package com.modlab.sandbox.engine.xposed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModuleApiFilterClassLoaderTest {
    private class RecordingParentLoader(private val known: Map<String, Class<*>>) : ClassLoader(null) {
        val requested = mutableListOf<String>()

        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            requested.add(name)
            return known[name] ?: throw ClassNotFoundException(name)
        }
    }

    @Test
    fun `allowlist covers modern libxposed, legacy xposed, XResources, and commons lang3 only`() {
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("io.github.libxposed.api.XposedModule"))
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("de.robv.android.xposed.XposedBridge"))
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("de.robv.android.xposed.callbacks.XC_LoadPackage"))
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("android.content.res.XResources"))
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("android.content.res.XResources\$ResourceNames"))
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("android.content.res.XModuleResources"))
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("android.content.res.XResForwarder"))
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("android.app.AndroidAppHelper"))
        assertTrue(ModuleApiFilterClassLoader.isAllowedApiClass("external.org.apache.commons.lang3.ClassUtils"))
        assertTrue(
            ModuleApiFilterClassLoader.isAllowedApiClass("external.org.apache.commons.lang3.reflect.MemberUtils"),
        )

        assertFalse(
            ModuleApiFilterClassLoader.isAllowedApiClass("com.modlab.sandbox.engine.xposed.XposedRuntimeEngine"),
        )
        assertFalse(ModuleApiFilterClassLoader.isAllowedApiClass("android.content.res.XResourcesFake"))
        assertFalse(ModuleApiFilterClassLoader.isAllowedApiClass("android.app.AndroidAppHelperFake"))
        assertFalse(ModuleApiFilterClassLoader.isAllowedApiClass("rg1"))
        assertFalse(ModuleApiFilterClassLoader.isAllowedApiClass("a.b"))
        assertFalse(ModuleApiFilterClassLoader.isAllowedApiClass("java.lang.String"))
    }

    @Test
    fun `delegates allowlisted API classes to apiParent and blocks obfuscated host classes`() {
        val apiParent = RecordingParentLoader(
            mapOf(
                "io.github.libxposed.api.XposedInterface" to io.github.libxposed.api.XposedInterface::class.java,
                "de.robv.android.xposed.XposedBridge" to de.robv.android.xposed.XposedBridge::class.java,
                "android.content.res.XResources" to android.content.res.XResources::class.java,
                "external.org.apache.commons.lang3.ClassUtils" to
                    external.org.apache.commons.lang3.ClassUtils::class.java,
                "rg1" to String::class.java,
            ),
        )
        val bootParent = RecordingParentLoader(mapOf("java.lang.String" to String::class.java))
        val filterLoader = ModuleApiFilterClassLoader(apiParent = apiParent, bootParent = bootParent)

        assertEquals(
            io.github.libxposed.api.XposedInterface::class.java,
            filterLoader.loadClass("io.github.libxposed.api.XposedInterface"),
        )
        assertEquals(
            de.robv.android.xposed.XposedBridge::class.java,
            filterLoader.loadClass("de.robv.android.xposed.XposedBridge"),
        )
        assertEquals(
            android.content.res.XResources::class.java,
            filterLoader.loadClass("android.content.res.XResources"),
        )
        assertEquals(
            external.org.apache.commons.lang3.ClassUtils::class.java,
            filterLoader.loadClass("external.org.apache.commons.lang3.ClassUtils"),
        )
        assertEquals(String::class.java, filterLoader.loadClass("java.lang.String"))

        // Obfuscated host class must NEVER be resolved from apiParent.
        assertThrows(ClassNotFoundException::class.java) {
            filterLoader.loadClass("rg1")
        }
        assertFalse("rg1" in apiParent.requested)
        assertTrue("rg1" in bootParent.requested)
    }
}
