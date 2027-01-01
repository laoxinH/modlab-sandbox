package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool

/**
 * Dynamically registers a virtual app's static manifest `<receiver>` declarations inside its
 * guest process so broadcasts targeting virtual apps (including cross-slot sibling broadcasts)
 * are delivered inside the sandbox instead of being missed by AMS.
 */
internal object StaticReceiverRegistrar {
    fun registerStaticReceivers(
        application: Application,
        environment: GuestEnvironment,
        resolvedProcessName: String,
    ): Int {
        val receivers = selectProcessReceivers(
            components = environment.packageRecord.components,
            packageName = environment.packageRecord.packageName,
            resolvedProcessName = resolvedProcessName,
        )
        var registeredCount = 0
        for (component in receivers) {
            val receiver = instantiateReceiver(component.className, environment.classLoader) ?: continue
            for (filterSpec in component.intentFilters) {
                val filter = buildIntentFilter(filterSpec) ?: continue
                val ok = runCatching {
                    application.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                }.isSuccess
                if (ok) registeredCount++
            }
        }
        return registeredCount
    }

    internal fun selectProcessReceivers(
        components: List<VirtualComponentRecord>,
        packageName: String,
        resolvedProcessName: String,
    ): List<VirtualComponentRecord> {
        val normalizedTarget = ProcessSlotPool.normalizeProcessName(packageName, resolvedProcessName)
        return components.filter { component ->
            component.kind == VirtualComponentKind.RECEIVER &&
                component.enabled &&
                component.intentFilters.any { it.actions.isNotEmpty() } &&
                ProcessSlotPool.normalizeProcessName(packageName, component.processName) == normalizedTarget
        }
    }

    private fun instantiateReceiver(className: String, classLoader: ClassLoader): BroadcastReceiver? = runCatching {
        val clazz = classLoader.loadClass(className)
        val ctor = clazz.getDeclaredConstructor()
        ctor.isAccessible = true
        ctor.newInstance() as? BroadcastReceiver
    }.getOrNull()

    private fun buildIntentFilter(spec: VirtualIntentFilter): IntentFilter? {
        if (spec.actions.isEmpty()) return null
        return IntentFilter().apply {
            spec.actions.forEach(::addAction)
            spec.categories.forEach(::addCategory)
            spec.schemes.forEach(::addDataScheme)
            spec.mimeTypes.forEach { mimeType -> runCatching { addDataType(mimeType) } }
        }
    }
}
