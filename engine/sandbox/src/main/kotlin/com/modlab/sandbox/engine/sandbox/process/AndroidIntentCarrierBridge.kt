package com.modlab.sandbox.engine.sandbox.process

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import com.modlab.sandbox.core.model.VirtualApp

/**
 * Android [IntentCarrierBridge] implementation that encodes guest target [Intent] fields as flat
 * primitives/strings plus serialized extras bytes (avoiding nested `Intent` extras blocked by
 * Android 17 `[IntentRedirect Hardening]`).
 *
 * For [StubComponentType.SERVICE], assigns a per-target-service distinct `action` so AMS
 * `Intent.filterEquals()` isolates each virtual service's `IBinder` record on `StubService$PN`.
 */
object AndroidIntentCarrierBridge : IntentCarrierBridge {
    override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent = Intent().apply {
        component = ComponentName(envelope.hostPackageName, envelope.stubClassName)
        flags = envelope.flags
        when (envelope.componentType) {
            StubComponentType.ACTIVITY -> action = buildActivityFilterAction(envelope)
            StubComponentType.SERVICE -> action = buildServiceFilterAction(envelope)
            StubComponentType.PROVIDER -> Unit
        }
        putExtra(StubIntentRewriter.EXTRA_SLOT_INDEX, envelope.slotIndex)
        putExtra(StubIntentRewriter.EXTRA_COMPONENT_TYPE, envelope.componentType.name)
        putExtra(StubIntentRewriter.EXTRA_HOST_PACKAGE, envelope.hostPackageName)
        putExtra(StubIntentRewriter.EXTRA_STUB_CLASS, envelope.stubClassName)
        putExtra(StubIntentRewriter.EXTRA_TARGET_PACKAGE, envelope.targetPackageName)
        putExtra(StubIntentRewriter.EXTRA_TARGET_CLASS, envelope.targetClassName)
        putExtra(StubIntentRewriter.EXTRA_USER_ID, envelope.userId)
        putExtra(StubIntentRewriter.EXTRA_TARGET_FLAGS, targetIntent.flags)
        targetIntent.action?.let { putExtra(StubIntentRewriter.EXTRA_TARGET_ACTION, it) }
        targetIntent.dataString?.let { putExtra(StubIntentRewriter.EXTRA_TARGET_DATA_URI, it) }
        targetIntent.type?.let { putExtra(StubIntentRewriter.EXTRA_TARGET_MIME_TYPE, it) }
        targetIntent.categories?.takeIf { it.isNotEmpty() }?.let { cats ->
            putStringArrayListExtra(StubIntentRewriter.EXTRA_TARGET_CATEGORIES, ArrayList(cats))
        }
        writeTargetExtras(this, targetIntent.extras)
    }

    override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? {
        val type = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_COMPONENT_TYPE)
            ?.let { raw -> StubComponentType.entries.firstOrNull { it.name == raw } }
        val meta = readStubMetadata(stubIntent)
        if (type == null || meta == null) return null

        val targetIntent = rebuildTargetIntent(stubIntent, meta)
        return UnwrappedStubIntent(
            targetIntent = targetIntent,
            envelope = StubIntentEnvelope(
                slotIndex = stubIntent.getIntExtra(StubIntentRewriter.EXTRA_SLOT_INDEX, -1),
                componentType = type,
                hostPackageName = meta.hostPkg,
                stubClassName = meta.stubClass,
                targetPackageName = meta.targetPkg,
                targetClassName = meta.targetClass,
                userId = stubIntent.getIntExtra(StubIntentRewriter.EXTRA_USER_ID, VirtualApp.DEFAULT_USER_ID),
                action = targetIntent.action,
                flags = targetIntent.flags,
            ),
        )
    }

    override fun readTargetComponent(intent: Intent): Pair<String, String>? {
        val component = intent.component ?: return null
        return component.packageName to component.className
    }

    override fun readAction(intent: Intent): String? = intent.action

    override fun readFlags(intent: Intent): Int = intent.flags

    private fun rebuildTargetIntent(stubIntent: Intent, meta: StubMetadataStrings): Intent = Intent().apply {
        component = ComponentName(meta.targetPkg, meta.targetClass)
        action = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_ACTION)
        flags = stubIntent.getIntExtra(StubIntentRewriter.EXTRA_TARGET_FLAGS, 0)
        val dataUri = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_DATA_URI)?.let(Uri::parse)
        val mimeType = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_MIME_TYPE)
        if (dataUri != null || mimeType != null) {
            setDataAndType(dataUri, mimeType)
        }
        stubIntent.getStringArrayListExtra(StubIntentRewriter.EXTRA_TARGET_CATEGORIES)
            ?.forEach { addCategory(it) }
        readTargetExtras(stubIntent)?.let { replaceExtras(it) }
    }

    private fun writeTargetExtras(stubIntent: Intent, extras: Bundle?) {
        if (extras == null) return
        val bytes = marshallBundleOrNull(extras)
        if (bytes != null) {
            stubIntent.putExtra(StubIntentRewriter.EXTRA_TARGET_EXTRAS_BYTES, bytes)
        } else {
            stubIntent.putExtra(StubIntentRewriter.EXTRA_TARGET_EXTRAS_BUNDLE, Bundle(extras))
        }
    }

    private fun readTargetExtras(stubIntent: Intent): Bundle? {
        val bytes = stubIntent.getByteArrayExtra(StubIntentRewriter.EXTRA_TARGET_EXTRAS_BYTES)
        if (bytes != null) {
            unmarshallBundleOrNull(bytes)?.let { return it }
        }
        return stubIntent.getBundleExtra(StubIntentRewriter.EXTRA_TARGET_EXTRAS_BUNDLE)
    }

    private fun marshallBundleOrNull(bundle: Bundle): ByteArray? {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            parcel.marshall()
        } catch (_: RuntimeException) {
            // Bundles containing IBinder/FileDescriptor cannot be marshalled to bytes; fallback to Bundle extra.
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun unmarshallBundleOrNull(bytes: ByteArray): Bundle? {
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            parcel.readBundle(null)
        } catch (_: RuntimeException) {
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun readStubMetadata(stubIntent: Intent): StubMetadataStrings? {
        val hostPkg = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_HOST_PACKAGE) ?: return null
        val stubClass = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_STUB_CLASS) ?: return null
        val targetPkg = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_PACKAGE)
        val targetClass = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_CLASS)
        return if (targetPkg == null || targetClass == null) {
            null
        } else {
            StubMetadataStrings(hostPkg, stubClass, targetPkg, targetClass)
        }
    }

    private data class StubMetadataStrings(
        val hostPkg: String,
        val stubClass: String,
        val targetPkg: String,
        val targetClass: String,
    )

    internal fun buildActivityFilterAction(envelope: StubIntentEnvelope): String =
        "$ACTIVITY_FILTER_ACTION_PREFIX${envelope.targetPackageName}/${envelope.targetClassName}"

    internal fun buildServiceFilterAction(envelope: StubIntentEnvelope): String {
        val base = "$SERVICE_FILTER_ACTION_PREFIX${envelope.targetPackageName}/${envelope.targetClassName}"
        return if (envelope.action.isNullOrBlank()) base else "$base:${envelope.action}"
    }

    private const val ACTIVITY_FILTER_ACTION_PREFIX = "com.modlab.sandbox.stub.ACTIVITY:"
    private const val SERVICE_FILTER_ACTION_PREFIX = "com.modlab.sandbox.stub.SERVICE:"
}
