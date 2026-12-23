package com.modlab.sandbox.core.model

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModuleScopeMatcherTest {
    @Test
    fun `staticScope ignores explicit scopes and matches only defaultScopes`() {
        val mod = module(staticScope = true, defaultScopes = listOf("com.default.app"))
        val explicit = listOf(ModuleScope(mod.packageName, "com.explicit.app", userId = 0))

        assertTrue(ModuleScopeMatcher.matchesTarget(mod, explicit, "com.default.app", userId = 0))
        assertTrue(ModuleScopeMatcher.matchesTarget(mod, explicit, "com.default.app", userId = 2))
        assertFalse(ModuleScopeMatcher.matchesTarget(mod, explicit, "com.explicit.app", userId = 0))
        assertFalse(ModuleScopeMatcher.matchesTarget(mod, explicit, "com.hunter.probe", userId = 0))
    }

    @Test
    fun `non-empty explicit scopes override defaultScopes and respect userId`() {
        val mod = module(staticScope = false, defaultScopes = listOf("com.default.app"))
        val explicit = listOf(ModuleScope(mod.packageName, "com.explicit.app", userId = 1))

        assertTrue(ModuleScopeMatcher.matchesTarget(mod, explicit, "com.explicit.app", userId = 1))
        assertFalse(ModuleScopeMatcher.matchesTarget(mod, explicit, "com.explicit.app", userId = 0))
        assertFalse(ModuleScopeMatcher.matchesTarget(mod, explicit, "com.default.app", userId = 0))
    }

    @Test
    fun `empty explicit scopes fall back to defaultScopes and never match unrelated packages`() {
        val withDefault = module(staticScope = false, defaultScopes = listOf("com.default.app"))
        val emptyBoth = module(staticScope = false, defaultScopes = emptyList())

        assertTrue(ModuleScopeMatcher.matchesTarget(withDefault, emptyList(), "com.default.app", userId = 0))
        assertFalse(ModuleScopeMatcher.matchesTarget(withDefault, emptyList(), "com.unrelated.app", userId = 0))
        assertFalse(ModuleScopeMatcher.matchesTarget(emptyBoth, emptyList(), "com.unrelated.app", userId = 0))
    }

    private fun module(staticScope: Boolean, defaultScopes: List<String>): XposedModule = XposedModule(
        packageName = "com.example.mod",
        name = "Demo Mod",
        versionName = "1.0.0",
        apiVersion = 102,
        source = ModuleSource.HOST_INSTALLED,
        apkPath = "/data/app/mod.apk",
        isEnabled = true,
        defaultScopes = defaultScopes,
        staticScope = staticScope,
    )
}
