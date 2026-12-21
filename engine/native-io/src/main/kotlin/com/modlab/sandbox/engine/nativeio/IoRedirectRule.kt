package com.modlab.sandbox.engine.nativeio

/** Single immutable absolute path prefix mapping from [sourcePrefix] to [targetPrefix]. */
data class IoRedirectRule(val sourcePrefix: String, val targetPrefix: String)

/**
 * Immutable rule snapshot pushed atomically to the C++20 PathRedirector.
 *
 * [sandboxRoots] prevents recursive redirection of already-redirected paths;
 * [exemptPrefixes] specifies pass-through paths that bypass redirection.
 */
data class IoRuleSnapshot(
    val rules: List<IoRedirectRule>,
    val sandboxRoots: Set<String> = emptySet(),
    val exemptPrefixes: Set<String> = emptySet(),
    val isolatedDenyPrefixes: Set<String> = emptySet(),
    val isolatedUid: Int = -1,
)

/** Result of evaluating a path against an [IoPathMatcher]. */
data class PathMatchResult(val resolvedPath: String, val redirected: Boolean, val matchedRule: IoRedirectRule? = null)

/** Lock-free telemetry snapshot from the optional ARM64 seccomp-bpf raw syscall interceptor. */
data class SeccompSyscallStats(
    val installed: Boolean = false,
    val trapCount: Long = 0L,
    val redirectCount: Long = 0L,
    val procVirtualizedCount: Long = 0L,
    val allowlistRangeCount: Int = 0,
)

/** Diagnostic snapshot of the Native IO interception engine. */
data class NativeIoStatus(
    val libraryLoaded: Boolean,
    val initialized: Boolean,
    val interceptionEnabled: Boolean,
    val backendName: String,
    val activeHookCount: Int,
    val ruleCount: Int,
    val seccompInstalled: Boolean = false,
    val seccompTrapCount: Long = 0L,
    val seccompRedirectCount: Long = 0L,
    val seccompProcVirtualizedCount: Long = 0L,
)

/** Structured sandbox path configuration used by [SandboxIoRuleBuilder]. */
data class SandboxIoConfig(
    val guestPackageName: String,
    val sandboxRootDir: String,
    val guestDataDir: String,
    val guestDeDataDir: String? = null,
    val guestNativeLibDir: String? = null,
    val guestExternalDataDir: String? = null,
    val guestExternalObbDir: String? = null,
    val guestExternalStorageDir: String? = null,
    val profilesDir: String? = null,
    val procCmdlineFile: String? = null,
    val userId: Int = 0,
    val hostPid: Int? = null,
    val exemptPrefixes: Set<String> = emptySet(),
    val extraRules: List<IoRedirectRule> = emptyList(),
)
