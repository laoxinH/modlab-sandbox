package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError

/**
 * Pure JVM builder that constructs canonical, validated [IoRuleSnapshot] instances
 * for Android 15+ virtualized guest apps without Android Framework dependencies.
 */
class SandboxIoRuleBuilder {
    private val rules = linkedMapOf<String, String>()
    private val sandboxRoots = linkedSetOf<String>()
    private val exemptPrefixes = linkedSetOf<String>()

    fun addRule(sourcePrefix: String, targetPrefix: String): SandboxIoRuleBuilder = apply {
        rules[sourcePrefix] = targetPrefix
    }

    fun addSandboxRoot(rootPath: String): SandboxIoRuleBuilder = apply {
        sandboxRoots += rootPath
    }

    fun addExemptPrefix(prefix: String): SandboxIoRuleBuilder = apply {
        exemptPrefixes += prefix
    }

    fun build(): AppResult<IoRuleSnapshot> {
        val validationError = validateEntries()
        if (validationError != null) {
            return AppResult.Failure(validationError)
        }

        val normalizedRules = linkedMapOf<String, String>()
        rules.forEach { (rawSource, rawTarget) ->
            val src = IoPathMatcher.normalizePath(rawSource)
            val dst = IoPathMatcher.normalizePath(rawTarget)
            if (src != dst) {
                normalizedRules[src] = dst
            }
        }

        val sortedRules = normalizedRules.entries
            .map { (src, dst) -> IoRedirectRule(sourcePrefix = src, targetPrefix = dst) }
            .sortedWith(
                compareByDescending<IoRedirectRule> { it.sourcePrefix.length }
                    .thenBy { it.sourcePrefix },
            )

        val normalizedRoots = buildSet {
            sandboxRoots.forEach { add(IoPathMatcher.normalizePath(it)) }
            sortedRules.forEach { add(it.targetPrefix) }
        }
        val normalizedExempts = exemptPrefixes.map(IoPathMatcher::normalizePath).toSet()

        return AppResult.Success(
            IoRuleSnapshot(
                rules = sortedRules,
                sandboxRoots = normalizedRoots,
                exemptPrefixes = normalizedExempts,
            ),
        )
    }

    private fun validateEntries(): EngineError.NativeIo? {
        val invalidRule = rules.entries.firstOrNull { (src, dst) ->
            !IoPathMatcher.isAbsolutePath(src) || !IoPathMatcher.isAbsolutePath(dst)
        }
        val invalidRoot = sandboxRoots.firstOrNull { !IoPathMatcher.isAbsolutePath(it) }
        val invalidExempt = exemptPrefixes.firstOrNull { !IoPathMatcher.isAbsolutePath(it) }
        return when {
            invalidRule != null -> invalidArgError(
                field = "rule",
                value = "${invalidRule.key} -> ${invalidRule.value}",
                reason = "rule source and target must be absolute paths",
            )

            invalidRoot != null -> invalidArgError(
                field = "sandboxRoot",
                value = invalidRoot,
                reason = "sandbox root must be an absolute path",
            )

            invalidExempt != null -> invalidArgError(
                field = "exemptPrefix",
                value = invalidExempt,
                reason = "exempt prefix must be an absolute path",
            )

            else -> null
        }
    }

    companion object {
        private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

        /** Standard root / Xposed artifact paths that a clean device never exposes. */
        internal val ROOT_ARTIFACT_HIDE_PREFIXES: List<String> = listOf(
            "/data/adb",
            "/sbin/.magisk",
            "/system/bin/su",
            "/system/xbin/su",
            "/system/sbin/su",
            "/vendor/bin/su",
            "/system/framework/XposedBridge.jar",
            "/system/framework/ZposedBridge.jar",
            "/system/lib/libxposed_art.so",
            "/system/lib64/libxposed_art.so",
        )

        /** Builds the canonical Android 15+ path redirection snapshot for a guest app. */
        fun forGuestApp(config: SandboxIoConfig): AppResult<IoRuleSnapshot> {
            val configError = validateConfig(config)
            if (configError != null) {
                return AppResult.Failure(configError)
            }

            val builder = SandboxIoRuleBuilder()
                .addSandboxRoot(config.sandboxRootDir)
                .addCoreDataRules(config)
                .addExternalStorageRules(config)
                .addRootArtifactHidingRules(config)
                .addProfileAndProcRules(config)

            config.exemptPrefixes.forEach(builder::addExemptPrefix)
            config.extraRules.forEach { builder.addRule(it.sourcePrefix, it.targetPrefix) }
            return builder.build()
        }

        private fun validateConfig(config: SandboxIoConfig): EngineError.NativeIo? = when {
            !PACKAGE_NAME_REGEX.matches(config.guestPackageName) -> invalidArgError(
                field = "guestPackageName",
                value = config.guestPackageName,
                reason = "invalid Android package name",
            )

            config.userId < 0 -> invalidArgError(
                field = "userId",
                value = config.userId.toString(),
                reason = "userId must be non-negative",
            )

            config.hostPid != null && config.hostPid <= 0 -> invalidArgError(
                field = "hostPid",
                value = config.hostPid.toString(),
                reason = "hostPid must be positive",
            )

            else -> null
        }

        private fun SandboxIoRuleBuilder.addCoreDataRules(config: SandboxIoConfig): SandboxIoRuleBuilder = apply {
            val pkg = config.guestPackageName
            val userId = config.userId
            addRule("/data/data/$pkg", config.guestDataDir)
            addRule("/data/user/0/$pkg", config.guestDataDir)
            addRule("/data/user/$userId/$pkg", config.guestDataDir)
            config.guestDeDataDir?.let { deDir ->
                addRule("/data/user_de/0/$pkg", deDir)
                addRule("/data/user_de/$userId/$pkg", deDir)
            }
            config.guestNativeLibDir?.let { libDir ->
                addRule("/data/data/$pkg/lib", libDir)
                addRule("/data/user/0/$pkg/lib", libDir)
                addRule("/data/user/$userId/$pkg/lib", libDir)
            }
        }

        private fun SandboxIoRuleBuilder.addExternalStorageRules(config: SandboxIoConfig): SandboxIoRuleBuilder =
            apply {
                val pkg = config.guestPackageName
                val userId = config.userId
                config.guestExternalStorageDir?.let { extRoot ->
                    addRule("/sdcard", extRoot)
                    addRule("/storage/emulated/0", extRoot)
                    addRule("/storage/emulated/$userId", extRoot)
                    addRule("/storage/self/primary", extRoot)
                }
                config.guestExternalDataDir?.let { extData ->
                    addRule("/sdcard/Android/data/$pkg", extData)
                    addRule("/storage/emulated/0/Android/data/$pkg", extData)
                    addRule("/storage/emulated/$userId/Android/data/$pkg", extData)
                    addRule("/storage/self/primary/Android/data/$pkg", extData)
                }
                config.guestExternalObbDir?.let { extObb ->
                    addRule("/sdcard/Android/obb/$pkg", extObb)
                    addRule("/storage/emulated/0/Android/obb/$pkg", extObb)
                    addRule("/storage/emulated/$userId/Android/obb/$pkg", extObb)
                    addRule("/storage/self/primary/Android/obb/$pkg", extObb)
                }
            }

        /**
         * Redirects well-known root / Xposed artifact paths to an empty sandbox namespace.
         *
         * A clean device returns ENOENT for these paths. Mapping them to a non-existent directory
         * under the sandbox root keeps stat/access/open latency on the normal filesystem fast path
         * instead of letting KernelSU/Magisk path hooks answer them, and prevents guest code from
         * observing root artifacts that the host device actually has. The target directory is
         * deliberately never created.
         */
        private fun SandboxIoRuleBuilder.addRootArtifactHidingRules(config: SandboxIoConfig): SandboxIoRuleBuilder =
            apply {
                val denyRoot = config.sandboxRootDir.trimEnd('/') + "/deny"
                for (prefix in ROOT_ARTIFACT_HIDE_PREFIXES) {
                    val leaf = prefix.trim('/').replace('/', '_')
                    addRule(prefix, "$denyRoot/$leaf")
                }
            }

        private fun SandboxIoRuleBuilder.addProfileAndProcRules(config: SandboxIoConfig): SandboxIoRuleBuilder = apply {
            val pkg = config.guestPackageName
            val userId = config.userId
            config.profilesDir?.let { profiles ->
                val base = IoPathMatcher.normalizePath(profiles)
                addRule("/data/misc/profiles/cur/0/$pkg", "$base/cur/$userId/$pkg")
                addRule("/data/misc/profiles/ref/0/$pkg", "$base/ref/$userId/$pkg")
                addRule("/data/misc/profiles/cur/$userId/$pkg", "$base/cur/$userId/$pkg")
                addRule("/data/misc/profiles/ref/$userId/$pkg", "$base/ref/$userId/$pkg")
            }
            config.procCmdlineFile?.let { cmdline ->
                addRule("/proc/self/cmdline", cmdline)
                config.hostPid?.let { pid ->
                    addRule("/proc/$pid/cmdline", cmdline)
                }
            }
        }

        private fun invalidArgError(field: String, value: String, reason: String): EngineError.NativeIo =
            NativeIoErrorMapper.mapError(
                operation = "SandboxIoRuleBuilder.build",
                statusCode = NativeIoStatusCode.ERR_INVALID_ARGUMENT,
                context = mapOf("field" to field, "value" to value, "reason" to reason),
            )
    }
}
