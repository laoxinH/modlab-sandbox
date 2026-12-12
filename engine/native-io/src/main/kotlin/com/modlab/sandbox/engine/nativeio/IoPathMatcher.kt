package com.modlab.sandbox.engine.nativeio

/**
 * Pure JVM path normalizer and longest-prefix matcher mirroring C++20 `PathRedirector`.
 *
 * Guarantees identical normalization, segment-boundary matching, longest-prefix priority,
 * exempt-prefix pass-through, and anti-recursion protection for already-redirected sandbox paths.
 */
class IoPathMatcher(snapshot: IoRuleSnapshot) {
    val normalizedRules: List<IoRedirectRule>
    val protectedRoots: List<String>
    val exemptPrefixes: List<String>

    init {
        val dedupedRules = linkedMapOf<String, String>()
        for (rule in snapshot.rules) {
            if (isAbsolutePath(rule.sourcePrefix) && isAbsolutePath(rule.targetPrefix)) {
                val src = normalizePath(rule.sourcePrefix)
                val dst = normalizePath(rule.targetPrefix)
                if (src != dst) {
                    dedupedRules[src] = dst
                }
            }
        }

        normalizedRules = dedupedRules.entries
            .map { (src, dst) -> IoRedirectRule(sourcePrefix = src, targetPrefix = dst) }
            .sortedWith(
                compareByDescending<IoRedirectRule> { it.sourcePrefix.length }
                    .thenBy { it.sourcePrefix },
            )

        val allProtected = buildList {
            addAll(snapshot.sandboxRoots)
            normalizedRules.forEach { add(it.targetPrefix) }
        }
        protectedRoots = normalizeAndSortPrefixes(allProtected)
        exemptPrefixes = normalizeAndSortPrefixes(snapshot.exemptPrefixes)
    }

    /** Resolves [rawPath] to its redirected path, or returns [rawPath] unchanged when no rule fires. */
    fun resolve(rawPath: String): String = match(rawPath).resolvedPath

    /** Returns true if [rawPath] is rewritten by an active redirection rule. */
    fun isRedirected(rawPath: String): Boolean = match(rawPath).redirected

    /** Evaluates [rawPath] and returns detailed match metadata. */
    fun match(rawPath: String): PathMatchResult {
        if (!isAbsolutePath(rawPath) || normalizedRules.isEmpty()) {
            return PathMatchResult(resolvedPath = rawPath, redirected = false)
        }

        val normalized = normalizePath(rawPath)
        val bypassed = matchesAnyPrefix(normalized, protectedRoots) ||
            matchesAnyPrefix(normalized, exemptPrefixes)
        val matchedRule = if (bypassed) {
            null
        } else {
            normalizedRules.firstOrNull { hasPathPrefix(normalized, it.sourcePrefix) }
        }

        return if (matchedRule == null) {
            PathMatchResult(resolvedPath = rawPath, redirected = false)
        } else {
            val rewritten = applyRule(normalized, matchedRule)
            PathMatchResult(resolvedPath = rewritten, redirected = true, matchedRule = matchedRule)
        }
    }

    private fun applyRule(normalizedPath: String, rule: IoRedirectRule): String {
        val suffix = if (rule.sourcePrefix == ROOT_PATH) {
            normalizedPath
        } else {
            normalizedPath.substring(rule.sourcePrefix.length)
        }
        return if (rule.targetPrefix == ROOT_PATH && suffix.isNotEmpty()) {
            suffix
        } else {
            rule.targetPrefix + suffix
        }
    }

    companion object {
        private const val ROOT_PATH = "/"

        fun isAbsolutePath(path: String): Boolean = path.startsWith(ROOT_PATH)

        /**
         * Normalizes an absolute POSIX path:
         * - collapses repeated `/`
         * - resolves `.` and `..` segments lexically (clamped at `/`)
         * - removes trailing `/` except for root `/`
         * Non-absolute paths are returned unchanged.
         */
        fun normalizePath(path: String): String {
            if (!isAbsolutePath(path)) {
                return path
            }
            val segments = ArrayDeque<String>()
            var index = 0
            val length = path.length
            while (index < length) {
                while (index < length && path[index] == '/') {
                    index++
                }
                val start = index
                while (index < length && path[index] != '/') {
                    index++
                }
                if (start < index) {
                    applySegment(segments, path.substring(start, index))
                }
            }
            return if (segments.isEmpty()) ROOT_PATH else segments.joinToString(separator = "/", prefix = "/")
        }

        /** Checks whether [path] equals [prefix] or is a descendant on a `/` segment boundary. */
        fun hasPathPrefix(path: String, prefix: String): Boolean {
            if (prefix.isEmpty() || path.length < prefix.length || !path.startsWith(prefix)) {
                return false
            }
            return prefix == ROOT_PATH || path.length == prefix.length || path[prefix.length] == '/'
        }

        private fun applySegment(segments: ArrayDeque<String>, segment: String) {
            when (segment) {
                "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeLast()
                else -> segments.addLast(segment)
            }
        }

        private fun normalizeAndSortPrefixes(prefixes: Collection<String>): List<String> = prefixes
            .asSequence()
            .filter(::isAbsolutePath)
            .map(::normalizePath)
            .distinct()
            .sortedWith(compareByDescending<String> { it.length }.thenBy { it })
            .toList()

        private fun matchesAnyPrefix(path: String, prefixes: List<String>): Boolean =
            prefixes.any { hasPathPrefix(path, it) }
    }
}
