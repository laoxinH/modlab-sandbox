package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent

/**
 * Shared system authority and external-intent classification rules for [GuestSlotProcessRouter].
 */
internal object GuestSlotRoutingRules {
    private val SYSTEM_AUTHORITIES = setOf(
        "settings",
        "media",
        "downloads",
        "contacts",
        "call_log",
        "user_dictionary",
        "com.android.contacts",
        "com.android.calendar",
    )
    private val SYSTEM_AUTHORITY_PREFIXES = listOf("android.", "com.android.", "com.google.android.")
    private val EXTERNAL_SYSTEM_ACTIONS = setOf(
        Intent.ACTION_GET_CONTENT,
        Intent.ACTION_OPEN_DOCUMENT,
        Intent.ACTION_CREATE_DOCUMENT,
        Intent.ACTION_OPEN_DOCUMENT_TREE,
        Intent.ACTION_PICK,
        Intent.ACTION_CHOOSER,
        "android.provider.action.PICK_IMAGES",
    )
    private val WEB_SCHEMES = setOf("http", "https")

    fun isKnownSystemAuthority(authority: String): Boolean =
        authority in SYSTEM_AUTHORITIES || SYSTEM_AUTHORITY_PREFIXES.any { authority.startsWith(it) }

    fun isExternalSystemIntent(intent: Intent): Boolean {
        val action = intent.action
        return when {
            intent.component != null || !intent.`package`.isNullOrBlank() -> false
            action == null -> true
            action in EXTERNAL_SYSTEM_ACTIONS -> true
            else -> action == Intent.ACTION_VIEW && intent.scheme in WEB_SCHEMES
        }
    }
}
