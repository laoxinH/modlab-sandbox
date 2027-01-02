package com.modlab.sandbox.engine.sandbox.runtime

import android.content.ContentProvider
import android.content.pm.ProviderInfo
import android.os.Bundle
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapReport
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualMetaEntry

/**
 * Resolves an installed guest [ContentProvider] instance inside the current `:pM` process.
 */
interface GuestProviderLookup {
    fun findInstalledProvider(authority: String): ContentProvider?

    fun instantiateAndAttach(
        authority: String,
        component: VirtualComponentRecord,
        report: GuestBootstrapReport,
    ): ContentProvider?
}

class ActivityThreadProviderLookup(
    private val reflector: HiddenApiReflector = HiddenApiReflector(),
    private val logger: ModLabLogger = NoOpModLabLogger,
) : GuestProviderLookup {
    @Suppress("UNCHECKED_CAST")
    override fun findInstalledProvider(authority: String): ContentProvider? {
        val providerMap = readActivityThreadProviderMap() ?: return null
        return providerMap.values
            .asSequence()
            .filterNotNull()
            .firstNotNullOfOrNull { record ->
                val localProvider = readField(record, "mLocalProvider") as? ContentProvider
                localProvider?.takeIf { matchesRecordAuthority(record, authority) }
            }
    }

    @Suppress("UNCHECKED_CAST")
    private fun readActivityThreadProviderMap(): Map<*, *>? {
        val atClass = (reflector.findClass(ACTIVITY_THREAD_CLASS) as? AppResult.Success)?.data
        val currentMethod = atClass?.let {
            (reflector.findMethod(it, "currentActivityThread") as? AppResult.Success)?.data
        }
        val activityThread = currentMethod?.let {
            (reflector.invokeMethod(it, null) as? AppResult.Success)?.data
        }
        val mapField = atClass?.let {
            (reflector.findField(it, "mProviderMap") as? AppResult.Success)?.data
        }
        return if (activityThread != null && mapField != null) {
            (reflector.getFieldValue(mapField, activityThread) as? AppResult.Success)?.data as? Map<*, *>
        } else {
            null
        }
    }

    override fun instantiateAndAttach(
        authority: String,
        component: VirtualComponentRecord,
        report: GuestBootstrapReport,
    ): ContentProvider? = runCatching {
        val env = report.environment
        val factory = env.appComponentFactory
        val provider = if (factory != null) {
            factory.instantiateProvider(env.classLoader, component.className)
        } else {
            val clazz = env.classLoader.loadClass(component.className)
            val ctor = clazz.getDeclaredConstructor()
            ctor.isAccessible = true
            ctor.newInstance() as ContentProvider
        }
        val info = ProviderInfo().apply {
            packageName = component.packageName
            name = component.className
            processName = component.processName
            exported = component.exported
            this.authority = component.authorities.joinToString(separator = ";")
            flags = component.flags
            grantUriPermissions = component.grantUriPermissions
            initOrder = component.initOrder
            multiprocess = component.multiprocess
            metaData = component.metaData.toProviderMetaBundle()
            applicationInfo = env.applicationInfo
            enabled = true
        }
        val attachContext = report.applicationSession.application ?: env.guestContext
        provider.attachInfo(attachContext, info)
        provider
    }.onFailure { cause ->
        logger.e(
            TAG,
            "Failed to instantiate guest ContentProvider on demand",
            mapOf("authority" to authority, "className" to component.className),
            cause,
        )
    }.getOrNull()

    private fun matchesRecordAuthority(record: Any, targetAuthority: String): Boolean {
        val names = readField(record, "mNames") as? Array<*>
        val matchedName = names != null && names.any { it == targetAuthority }
        val info = readField(record, "mHolder")?.let { readField(it, "info") as? ProviderInfo }
        val matchedInfo = info?.authority
            ?.split(';')
            ?.any { it.trim() == targetAuthority } == true
        return matchedName || matchedInfo
    }

    private fun readField(target: Any, name: String): Any? {
        val field = (reflector.findField(target.javaClass, name) as? AppResult.Success)?.data ?: return null
        return (reflector.getFieldValue(field, target) as? AppResult.Success)?.data
    }

    private fun List<VirtualMetaEntry>.toProviderMetaBundle(): Bundle? {
        if (isEmpty()) return null
        return Bundle().also { bundle ->
            for (entry in this) {
                when (entry.type) {
                    VirtualMetaEntry.TYPE_STRING -> bundle.putString(entry.key, entry.value)
                    VirtualMetaEntry.TYPE_INT -> entry.value.toIntOrNull()?.let { bundle.putInt(entry.key, it) }
                    VirtualMetaEntry.TYPE_BOOLEAN -> bundle.putBoolean(entry.key, entry.value.toBoolean())
                    VirtualMetaEntry.TYPE_FLOAT -> entry.value.toFloatOrNull()?.let { bundle.putFloat(entry.key, it) }
                    VirtualMetaEntry.TYPE_LONG -> entry.value.toLongOrNull()?.let { bundle.putLong(entry.key, it) }
                }
            }
        }
    }

    companion object {
        private const val ACTIVITY_THREAD_CLASS = "android.app.ActivityThread"
        private const val TAG = "GuestProviderLookup"
    }
}
