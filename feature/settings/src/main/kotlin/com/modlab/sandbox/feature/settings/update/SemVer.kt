package com.modlab.sandbox.feature.settings.update

/**
 * Pure JVM Semantic Versioning parser and comparator supporting `v`-prefixed tags,
 * `major.minor.patch`, and optional pre-release identifiers (e.g. `1.3.0-rc.1 < 1.3.0`).
 */
data class SemVer(val major: Int, val minor: Int, val patch: Int, val preRelease: String? = null) :
    Comparable<SemVer> {
    fun isNewerThan(other: SemVer): Boolean = compareTo(other) > 0

    override fun compareTo(other: SemVer): Int = when {
        major != other.major -> major.compareTo(other.major)
        minor != other.minor -> minor.compareTo(other.minor)
        patch != other.patch -> patch.compareTo(other.patch)
        else -> comparePreRelease(preRelease, other.preRelease)
    }

    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        if (!preRelease.isNullOrBlank()) append('-').append(preRelease)
    }

    companion object {
        private val SEMVER_REGEX = Regex(
            """^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""",
        )

        fun parseOrNull(raw: String?): SemVer? {
            val match = raw?.trim()?.takeIf { it.isNotEmpty() }?.let(SEMVER_REGEX::matchEntire)
            val major = match?.groupValues?.get(1)?.toIntOrNull()
            val minor = match?.groupValues?.get(2)?.ifEmpty { "0" }?.toIntOrNull()
            val patch = match?.groupValues?.get(3)?.ifEmpty { "0" }?.toIntOrNull()
            return if (match != null && major != null && minor != null && patch != null) {
                SemVer(
                    major = major,
                    minor = minor,
                    patch = patch,
                    preRelease = match.groupValues[4].takeIf { it.isNotEmpty() },
                )
            } else {
                null
            }
        }

        private fun comparePreRelease(left: String?, right: String?): Int = when {
            left == right -> 0
            left == null -> 1
            right == null -> -1
            else -> comparePreReleaseSegments(left.split('.'), right.split('.'))
        }

        private fun comparePreReleaseSegments(leftParts: List<String>, rightParts: List<String>): Int {
            val limit = minOf(leftParts.size, rightParts.size)
            val diff = (0 until limit)
                .asSequence()
                .map { idx -> comparePreReleasePart(leftParts[idx], rightParts[idx]) }
                .firstOrNull { it != 0 }
            return diff ?: leftParts.size.compareTo(rightParts.size)
        }

        private fun comparePreReleasePart(a: String, b: String): Int {
            val aNum = a.toLongOrNull()
            val bNum = b.toLongOrNull()
            return when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                aNum != null -> -1
                bNum != null -> 1
                else -> a.compareTo(b)
            }
        }
    }
}
