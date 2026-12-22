package com.modlab.sandbox.core.designsystem.components

/**
 * Structured plain-language + technical explanation shown when the user taps a `?` info icon
 * next to any non-obvious option across Settings, Apps, and Modules.
 */
data class ModLabOptionInfoSpec(
    val title: String,
    val summary: String,
    val recommendation: String,
    val impact: String,
    val technicalDetails: String,
    val recommendationTone: ModLabIconTone = ModLabIconTone.PRIMARY,
)
