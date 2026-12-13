package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError

/**
 * Configuration for C++20 `ProcVirtualizer` (`/proc` filtering, path rewriting,
 * Double-Guard `readlink` desanitization, and `Name:` spoofing).
 */
data class ProcStealthConfig(
    val hideTokens: List<String> = emptyList(),
    val pathRewrites: List<Pair<String, String>> = emptyList(),
    val reverseReadlinkRewrites: List<Pair<String, String>> = emptyList(),
    val processShortName: String = "",
    val processCmdline: String = "",
    val tempFallbackDir: String = "",
) {
    /** Validates and normalizes all fields before pushing across JNI. */
    fun normalized(): AppResult<ProcStealthConfig> {
        val error = validate()
        if (error != null) {
            return AppResult.Failure(error)
        }

        val cleanTokens = hideTokens.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .toList()
        val cleanPathRewrites = normalizePairs(pathRewrites, normalizePathsOnly = false)
        val cleanReadlinkRewrites = normalizePairs(reverseReadlinkRewrites, normalizePathsOnly = true)
        val cleanShortName = normalizeShortName(processShortName)
        val cleanCmdline = processCmdline.trim()
        val cleanTempDir = tempFallbackDir.trim().let { raw ->
            if (raw.isEmpty()) "" else IoPathMatcher.normalizePath(raw)
        }

        return AppResult.Success(
            ProcStealthConfig(
                hideTokens = cleanTokens,
                pathRewrites = cleanPathRewrites,
                reverseReadlinkRewrites = cleanReadlinkRewrites,
                processShortName = cleanShortName,
                processCmdline = cleanCmdline,
                tempFallbackDir = cleanTempDir,
            ),
        )
    }

    private fun validate(): EngineError.NativeIo? = validateTokens()
        ?: validatePathRewrites()
        ?: validateReadlinkRewrites()
        ?: validateMetadataFields()

    private fun validateTokens(): EngineError.NativeIo? {
        val badToken = hideTokens.firstOrNull(::containsControlChar)
        return badToken?.let {
            invalidArg("hideTokens", it, "hide token must not contain newline or NUL characters")
        }
    }

    private fun validatePathRewrites(): EngineError.NativeIo? {
        val badPair = pathRewrites.firstOrNull { (src, dst) ->
            src.isBlank() || containsControlChar(src) || containsControlChar(dst)
        }
        return badPair?.let { (src, dst) ->
            invalidArg("pathRewrites", "$src -> $dst", "path rewrite source must be non-blank and control-free")
        }
    }

    private fun validateReadlinkRewrites(): EngineError.NativeIo? {
        val badPair = reverseReadlinkRewrites.firstOrNull { (src, dst) ->
            !IoPathMatcher.isAbsolutePath(src.trim()) ||
                !IoPathMatcher.isAbsolutePath(dst.trim()) ||
                containsControlChar(src) ||
                containsControlChar(dst)
        }
        return badPair?.let { (src, dst) ->
            invalidArg("reverseReadlinkRewrites", "$src -> $dst", "readlink rewrite paths must be absolute")
        }
    }

    private fun validateMetadataFields(): EngineError.NativeIo? {
        val trimmedTemp = tempFallbackDir.trim()
        return when {
            containsControlChar(processShortName) -> invalidArg(
                field = "processShortName",
                value = processShortName,
                reason = "processShortName must not contain newline or NUL characters",
            )

            containsControlChar(processCmdline) -> invalidArg(
                field = "processCmdline",
                value = processCmdline,
                reason = "processCmdline must not contain newline or NUL characters",
            )

            trimmedTemp.isNotEmpty() && (
                !IoPathMatcher.isAbsolutePath(
                    trimmedTemp,
                ) || containsControlChar(trimmedTemp)
                ) ->
                invalidArg(
                    field = "tempFallbackDir",
                    value = tempFallbackDir,
                    reason = "tempFallbackDir must be an absolute path",
                )

            else -> null
        }
    }

    companion object {
        /** Linux `TASK_COMM_LEN - 1` maximum byte length for `prctl(PR_SET_NAME)`. */
        const val MAX_PROCESS_SHORT_NAME_LENGTH = 15

        /** Validates and normalizes a standalone process short name for `prctl(PR_SET_NAME)`. */
        fun validateProcessShortName(name: String): AppResult<String> {
            val trimmed = name.trim()
            if (trimmed.isEmpty() || containsControlChar(trimmed)) {
                return AppResult.Failure(
                    invalidArg(
                        field = "processShortName",
                        value = name,
                        reason = "processShortName must be non-blank and free of control characters",
                    ),
                )
            }
            return AppResult.Success(normalizeShortName(trimmed))
        }

        internal fun normalizeShortName(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.length <= MAX_PROCESS_SHORT_NAME_LENGTH) {
                trimmed
            } else {
                trimmed.takeLast(MAX_PROCESS_SHORT_NAME_LENGTH)
            }
        }

        internal fun flattenPairs(pairs: List<Pair<String, String>>): Array<String> = Array(pairs.size * 2) { index ->
            val pair = pairs[index / 2]
            if (index % 2 == 0) pair.first else pair.second
        }

        private fun normalizePairs(
            pairs: List<Pair<String, String>>,
            normalizePathsOnly: Boolean,
        ): List<Pair<String, String>> {
            val deduped = linkedMapOf<String, String>()
            pairs.forEach { (rawSrc, rawDst) ->
                val src = normalizeEntry(rawSrc, normalizePathsOnly)
                val dst = normalizeEntry(rawDst, normalizePathsOnly)
                if (src.isNotEmpty() && src != dst) {
                    deduped[src] = dst
                }
            }
            return deduped.entries
                .map { (src, dst) -> src to dst }
                .sortedWith(compareByDescending<Pair<String, String>> { it.first.length }.thenBy { it.first })
        }

        private fun normalizeEntry(raw: String, forcePathNormalization: Boolean): String {
            val trimmed = raw.trim()
            return if (forcePathNormalization || IoPathMatcher.isAbsolutePath(trimmed)) {
                IoPathMatcher.normalizePath(trimmed)
            } else {
                trimmed
            }
        }

        private fun containsControlChar(value: String): Boolean =
            value.any { ch -> ch == '\u0000' || ch == '\n' || ch == '\r' }

        private fun invalidArg(field: String, value: String, reason: String): EngineError.NativeIo =
            NativeIoErrorMapper.mapError(
                operation = "ProcStealthConfig.validate",
                statusCode = NativeIoStatusCode.ERR_INVALID_ARGUMENT,
                context = mapOf("field" to field, "value" to value, "reason" to reason),
            )
    }
}
