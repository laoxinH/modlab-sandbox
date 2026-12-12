package com.modlab.sandbox.core.common.reflection

import java.lang.reflect.Method

/**
 * Pure method signature matcher supporting exact lookup, primitive/boxed equivalence,
 * assignability, wildcard (`null`) slots, and ordered-subsequence matching for Android 15–17+
 * hidden methods that occasionally add extra trailing or intermediate parameters across releases.
 */
internal object MethodSignatureMatcher {
    private val primitiveToWrapper: Map<Class<*>, Class<*>> = mapOf(
        Boolean::class.javaPrimitiveType!! to Boolean::class.javaObjectType,
        Byte::class.javaPrimitiveType!! to Byte::class.javaObjectType,
        Char::class.javaPrimitiveType!! to Char::class.javaObjectType,
        Short::class.javaPrimitiveType!! to Short::class.javaObjectType,
        Int::class.javaPrimitiveType!! to Int::class.javaObjectType,
        Long::class.javaPrimitiveType!! to Long::class.javaObjectType,
        Float::class.javaPrimitiveType!! to Float::class.javaObjectType,
        Double::class.javaPrimitiveType!! to Double::class.javaObjectType,
    )

    fun matchesExact(actual: Array<Class<*>>, expected: List<Class<*>>): Boolean =
        actual.size == expected.size && actual.indices.all { i -> isExactOrBoxedMatch(actual[i], expected[i]) }

    /**
     * Scores candidate methods by signature closeness. Higher score wins; `null` means no match.
     *
     * Priority tiers:
     * 1. Exact arity + exact/boxed types (3000+)
     * 2. Exact arity + assignable/wildcard types (2000+)
     * 3. Superset arity containing all non-null expected types in order (1000+)
     */
    fun selectBestFuzzyMatch(candidates: List<Method>, expectedTypes: List<Class<*>?>): Method? = candidates
        .mapNotNull { method -> scoreMethod(method, expectedTypes)?.let { score -> method to score } }
        .maxByOrNull { (_, score) -> score }
        ?.first

    private fun scoreMethod(method: Method, expectedTypes: List<Class<*>?>): Int? {
        val actual = method.parameterTypes
        return when {
            expectedTypes.isEmpty() -> scoreNoHint(actual)
            actual.size == expectedTypes.size -> scoreSameArity(actual, expectedTypes)
            actual.size > expectedTypes.size -> scoreSubsequence(actual, expectedTypes)
            else -> null
        }
    }

    private fun scoreNoHint(actual: Array<Class<*>>): Int =
        if (actual.isEmpty()) SCORE_EXACT_BASE else SCORE_NO_HINT_BASE - actual.size

    private fun scoreSameArity(actual: Array<Class<*>>, expected: List<Class<*>?>): Int? {
        var score = 0
        var exactCount = 0
        for (i in actual.indices) {
            val slotScore = scoreParameter(actual[i], expected[i]) ?: return null
            if (slotScore == SLOT_EXACT) exactCount++
            score += slotScore
        }
        val base = if (exactCount == actual.size) SCORE_EXACT_BASE else SCORE_ASSIGNABLE_BASE
        return base + score
    }

    private fun scoreSubsequence(actual: Array<Class<*>>, expected: List<Class<*>?>): Int? {
        val nonNullExpected = expected.filterNotNull()
        if (nonNullExpected.isEmpty()) return null
        var expectedIndex = 0
        var score = 0
        for (actualType in actual) {
            if (expectedIndex >= nonNullExpected.size) break
            val slotScore = scoreParameter(actualType, nonNullExpected[expectedIndex])
            if (slotScore != null) {
                score += slotScore
                expectedIndex++
            }
        }
        return if (expectedIndex == nonNullExpected.size) {
            SCORE_SUBSEQUENCE_BASE + score - (actual.size - nonNullExpected.size)
        } else {
            null
        }
    }

    private fun scoreParameter(actual: Class<*>, expected: Class<*>?): Int? = when {
        expected == null -> SLOT_WILDCARD
        isExactOrBoxedMatch(actual, expected) -> SLOT_EXACT
        isAssignableCompatible(actual, expected) -> SLOT_ASSIGNABLE
        else -> null
    }

    private fun isExactOrBoxedMatch(actual: Class<*>, expected: Class<*>): Boolean =
        actual == expected || normalizeType(actual) == normalizeType(expected)

    private fun isAssignableCompatible(actual: Class<*>, expected: Class<*>): Boolean {
        val normActual = normalizeType(actual)
        val normExpected = normalizeType(expected)
        return normActual.isAssignableFrom(normExpected) || normExpected.isAssignableFrom(normActual)
    }

    private fun normalizeType(clazz: Class<*>): Class<*> = primitiveToWrapper[clazz] ?: clazz

    private const val SCORE_EXACT_BASE = 3000
    private const val SCORE_ASSIGNABLE_BASE = 2000
    private const val SCORE_SUBSEQUENCE_BASE = 1000
    private const val SCORE_NO_HINT_BASE = 500
    private const val SLOT_EXACT = 10
    private const val SLOT_ASSIGNABLE = 5
    private const val SLOT_WILDCARD = 1
}
