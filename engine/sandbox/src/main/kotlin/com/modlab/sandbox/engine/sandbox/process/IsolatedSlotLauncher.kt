package com.modlab.sandbox.engine.sandbox.process

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import java.io.File

/**
 * Compact, self-contained metadata delivered to a genuine `android:isolatedProcess="true"`
 * `StubIsolatedService$I<k>` via flat `Intent` extras so the isolated process never needs disk
 * access, `SandboxIpcProvider`, Native IO hooks, or LSPlant.
 */
data class IsolatedLaunchSpec(
    val slotIndex: Int,
    val hostPackageName: String,
    val packageName: String,
    val serviceClassName: String,
    val processName: String,
    val apkPath: String,
    val splitApkPaths: List<String> = emptyList(),
    val nativeLibDir: String = "",
    val applicationClassName: String? = null,
    val targetSdkVersion: Int = 35,
    val minSdkVersion: Int = 21,
    val appFlags: Int = 0,
    val theme: Int = 0,
)

data class UnwrappedIsolatedIntent(val spec: IsolatedLaunchSpec, val targetIntent: Intent)

/**
 * Abstraction over Android [Intent] parcel/extra manipulation so [IsolatedSlotLauncher] is
 * 100% JVM-testable without Robolectric.
 */
interface IsolatedIntentCarrierBridge {
    fun wrapIsolatedIntent(targetIntent: Intent, spec: IsolatedLaunchSpec): Intent

    fun unwrapIsolatedIntent(stubIntent: Intent): UnwrappedIsolatedIntent?
}

object IsolatedSlotLauncher {
    const val EXTRA_ISO_SLOT_INDEX = "com.modlab.sandbox.iso.SLOT_INDEX"
    const val EXTRA_ISO_HOST_PACKAGE = "com.modlab.sandbox.iso.HOST_PACKAGE"
    const val EXTRA_ISO_PACKAGE_NAME = "com.modlab.sandbox.iso.PACKAGE_NAME"
    const val EXTRA_ISO_SERVICE_CLASS = "com.modlab.sandbox.iso.SERVICE_CLASS"
    const val EXTRA_ISO_PROCESS_NAME = "com.modlab.sandbox.iso.PROCESS_NAME"
    const val EXTRA_ISO_APK_PATH = "com.modlab.sandbox.iso.APK_PATH"
    const val EXTRA_ISO_SPLIT_APK_PATHS = "com.modlab.sandbox.iso.SPLIT_APK_PATHS"
    const val EXTRA_ISO_NATIVE_LIB_DIR = "com.modlab.sandbox.iso.NATIVE_LIB_DIR"
    const val EXTRA_ISO_APP_CLASS = "com.modlab.sandbox.iso.APP_CLASS"
    const val EXTRA_ISO_TARGET_SDK = "com.modlab.sandbox.iso.TARGET_SDK"
    const val EXTRA_ISO_MIN_SDK = "com.modlab.sandbox.iso.MIN_SDK"
    const val EXTRA_ISO_APP_FLAGS = "com.modlab.sandbox.iso.APP_FLAGS"
    const val EXTRA_ISO_APP_THEME = "com.modlab.sandbox.iso.APP_THEME"

    private const val ISO_ACTION_PREFIX = "com.modlab.sandbox.stub.ISO_SERVICE:"
    private const val ARM64_APK_LIB_SUFFIX = "!/lib/arm64-v8a"

    fun buildFilterAction(spec: IsolatedLaunchSpec, targetAction: String?): String {
        val base = "$ISO_ACTION_PREFIX${spec.packageName}/${spec.serviceClassName}"
        return if (targetAction.isNullOrBlank()) base else "$base:$targetAction"
    }

    /**
     * Builds a linker library search path that works for both `extractNativeLibs=true`
     * (`/data/app/.../lib/arm64`) and `extractNativeLibs=false` (uncompressed `.so` inside
     * `base.apk!/lib/arm64-v8a` and split APKs).
     */
    fun buildIsolatedLibrarySearchPath(
        nativeLibDir: String,
        apkPath: String,
        splitApkPaths: List<String> = emptyList(),
    ): String = buildList {
        nativeLibDir.takeIf { it.isNotBlank() }?.let(::add)
        apkPath.takeIf { it.isNotBlank() }?.let { add("$it$ARM64_APK_LIB_SUFFIX") }
        splitApkPaths.filter { it.isNotBlank() }.forEach { add("$it$ARM64_APK_LIB_SUFFIX") }
    }.distinct().joinToString(separator = File.pathSeparator)

    fun wrapServiceIntent(
        targetIntent: Intent,
        spec: IsolatedLaunchSpec,
        carrier: IsolatedIntentCarrierBridge = AndroidIsolatedIntentCarrierBridge,
    ): Intent = carrier.wrapIsolatedIntent(targetIntent, spec)

    fun unwrapServiceIntent(
        stubIntent: Intent,
        carrier: IsolatedIntentCarrierBridge = AndroidIsolatedIntentCarrierBridge,
    ): UnwrappedIsolatedIntent? = carrier.unwrapIsolatedIntent(stubIntent)
}

/**
 * Android [IsolatedIntentCarrierBridge] encoding [IsolatedLaunchSpec] plus the guest target
 * [Intent] as flat primitives/strings and marshalled extras bytes (Android 17
 * `IntentRedirect Hardening` safe; no nested [Intent] extra).
 */
object AndroidIsolatedIntentCarrierBridge : IsolatedIntentCarrierBridge {
    override fun wrapIsolatedIntent(targetIntent: Intent, spec: IsolatedLaunchSpec): Intent = Intent().apply {
        component = ComponentName(
            spec.hostPackageName,
            StubComponentNames.stubIsolatedServiceClassName(spec.slotIndex),
        )
        action = IsolatedSlotLauncher.buildFilterAction(spec, targetIntent.action)
        flags = targetIntent.flags
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_SLOT_INDEX, spec.slotIndex)
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_HOST_PACKAGE, spec.hostPackageName)
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_PACKAGE_NAME, spec.packageName)
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_SERVICE_CLASS, spec.serviceClassName)
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_PROCESS_NAME, spec.processName)
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_APK_PATH, spec.apkPath)
        if (spec.splitApkPaths.isNotEmpty()) {
            putStringArrayListExtra(IsolatedSlotLauncher.EXTRA_ISO_SPLIT_APK_PATHS, ArrayList(spec.splitApkPaths))
        }
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_NATIVE_LIB_DIR, spec.nativeLibDir)
        spec.applicationClassName?.takeIf { it.isNotBlank() }?.let {
            putExtra(IsolatedSlotLauncher.EXTRA_ISO_APP_CLASS, it)
        }
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_TARGET_SDK, spec.targetSdkVersion)
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_MIN_SDK, spec.minSdkVersion)
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_APP_FLAGS, spec.appFlags)
        putExtra(IsolatedSlotLauncher.EXTRA_ISO_APP_THEME, spec.theme)
        encodeTargetIntentFields(this, targetIntent)
    }

    override fun unwrapIsolatedIntent(stubIntent: Intent): UnwrappedIsolatedIntent? {
        val slotIndex = stubIntent.getIntExtra(IsolatedSlotLauncher.EXTRA_ISO_SLOT_INDEX, -1)
        val hostPkg = stubIntent.getStringExtra(IsolatedSlotLauncher.EXTRA_ISO_HOST_PACKAGE)
        val pkgName = stubIntent.getStringExtra(IsolatedSlotLauncher.EXTRA_ISO_PACKAGE_NAME)
        val svcClass = stubIntent.getStringExtra(IsolatedSlotLauncher.EXTRA_ISO_SERVICE_CLASS)
        val apkPath = stubIntent.getStringExtra(IsolatedSlotLauncher.EXTRA_ISO_APK_PATH)
        val missingRequired = !StubComponentNames.isValidIsolatedSlotIndex(slotIndex) ||
            hostPkg.isNullOrBlank() ||
            pkgName.isNullOrBlank() ||
            svcClass.isNullOrBlank() ||
            apkPath.isNullOrBlank()
        if (missingRequired) return null

        val spec = IsolatedLaunchSpec(
            slotIndex = slotIndex,
            hostPackageName = hostPkg,
            packageName = pkgName,
            serviceClassName = svcClass,
            processName = stubIntent.getStringExtra(IsolatedSlotLauncher.EXTRA_ISO_PROCESS_NAME)
                ?.takeIf { it.isNotBlank() } ?: pkgName,
            apkPath = apkPath,
            splitApkPaths = stubIntent.getStringArrayListExtra(IsolatedSlotLauncher.EXTRA_ISO_SPLIT_APK_PATHS)
                .orEmpty(),
            nativeLibDir = stubIntent.getStringExtra(IsolatedSlotLauncher.EXTRA_ISO_NATIVE_LIB_DIR).orEmpty(),
            applicationClassName = stubIntent.getStringExtra(IsolatedSlotLauncher.EXTRA_ISO_APP_CLASS),
            targetSdkVersion = stubIntent.getIntExtra(IsolatedSlotLauncher.EXTRA_ISO_TARGET_SDK, 35),
            minSdkVersion = stubIntent.getIntExtra(IsolatedSlotLauncher.EXTRA_ISO_MIN_SDK, 21),
            appFlags = stubIntent.getIntExtra(IsolatedSlotLauncher.EXTRA_ISO_APP_FLAGS, 0),
            theme = stubIntent.getIntExtra(IsolatedSlotLauncher.EXTRA_ISO_APP_THEME, 0),
        )
        return UnwrappedIsolatedIntent(spec = spec, targetIntent = rebuildTargetIntent(stubIntent, spec))
    }

    private fun encodeTargetIntentFields(stubIntent: Intent, targetIntent: Intent) {
        stubIntent.putExtra(StubIntentRewriter.EXTRA_TARGET_FLAGS, targetIntent.flags)
        targetIntent.action?.let { stubIntent.putExtra(StubIntentRewriter.EXTRA_TARGET_ACTION, it) }
        targetIntent.dataString?.let { stubIntent.putExtra(StubIntentRewriter.EXTRA_TARGET_DATA_URI, it) }
        targetIntent.type?.let { stubIntent.putExtra(StubIntentRewriter.EXTRA_TARGET_MIME_TYPE, it) }
        targetIntent.categories?.takeIf { it.isNotEmpty() }?.let { cats ->
            stubIntent.putStringArrayListExtra(StubIntentRewriter.EXTRA_TARGET_CATEGORIES, ArrayList(cats))
        }
        val extras = targetIntent.extras ?: return
        val bytes = marshallBundleOrNull(extras)
        if (bytes != null) {
            stubIntent.putExtra(StubIntentRewriter.EXTRA_TARGET_EXTRAS_BYTES, bytes)
        } else {
            stubIntent.putExtra(StubIntentRewriter.EXTRA_TARGET_EXTRAS_BUNDLE, Bundle(extras))
        }
    }

    private fun rebuildTargetIntent(stubIntent: Intent, spec: IsolatedLaunchSpec): Intent = Intent().apply {
        component = ComponentName(spec.packageName, spec.serviceClassName)
        action = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_ACTION)
        flags = stubIntent.getIntExtra(StubIntentRewriter.EXTRA_TARGET_FLAGS, 0)
        val dataUri = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_DATA_URI)?.let(Uri::parse)
        val mimeType = stubIntent.getStringExtra(StubIntentRewriter.EXTRA_TARGET_MIME_TYPE)
        if (dataUri != null || mimeType != null) {
            setDataAndType(dataUri, mimeType)
        }
        stubIntent.getStringArrayListExtra(StubIntentRewriter.EXTRA_TARGET_CATEGORIES)?.forEach(::addCategory)
        val bytes = stubIntent.getByteArrayExtra(StubIntentRewriter.EXTRA_TARGET_EXTRAS_BYTES)
        val restored = bytes?.let(::unmarshallBundleOrNull)
            ?: stubIntent.getBundleExtra(StubIntentRewriter.EXTRA_TARGET_EXTRAS_BUNDLE)
        if (restored != null) {
            replaceExtras(restored)
        }
    }

    private fun marshallBundleOrNull(bundle: Bundle): ByteArray? {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            parcel.marshall()
        } catch (_: RuntimeException) {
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
}
