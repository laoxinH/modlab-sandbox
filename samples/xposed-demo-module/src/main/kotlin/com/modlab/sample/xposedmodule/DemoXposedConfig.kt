package com.modlab.sample.xposedmodule

import android.os.Bundle
import io.github.libxposed.service.IXposedService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared preference keys and in-process [IXposedService] holder for the golden `libxposed 102`
 * demo module.
 */
object DemoXposedConfig {
    const val PREFS_GROUP = "demo_prefs"
    const val KEY_CUSTOM_BANNER_ENABLED = "custom_banner_enabled"
    const val KEY_CUSTOM_BANNER_TEXT = "custom_banner_text"
    const val DEFAULT_HOOKED_BANNER = "HOOKED_BY_MODLAB_LSPLANT_102"
    const val CUSTOM_HOOKED_BANNER = "HOOKED_WITH_REMOTE_PREFS_102"
    const val KEY_PREFS_MAP = "map"
    const val KEY_PREFS_PUT = "put"

    fun resolveEffectiveBanner(customEnabled: Boolean, customText: String?): String = if (customEnabled) {
        customText?.trim()?.takeIf { it.isNotEmpty() } ?: CUSTOM_HOOKED_BANNER
    } else {
        DEFAULT_HOOKED_BANNER
    }
}

data class DemoServiceSnapshot(
    val isConnected: Boolean = false,
    val frameworkName: String = "",
    val frameworkVersion: String = "",
    val apiVersion: Int = 0,
    val scopes: List<String> = emptyList(),
    val customBannerEnabled: Boolean = false,
    val customBannerText: String = DemoXposedConfig.CUSTOM_HOOKED_BANNER,
)

object DemoXposedServiceClient {
    private val mutableService = MutableStateFlow<IXposedService?>(null)
    val serviceFlow: StateFlow<IXposedService?> = mutableService.asStateFlow()

    fun attachService(service: IXposedService?) {
        mutableService.value = service
    }

    @Suppress("DEPRECATION")
    fun readSnapshot(): DemoServiceSnapshot {
        val svc = mutableService.value ?: return DemoServiceSnapshot(isConnected = false)
        return runCatching {
            val prefsBundle = svc.requestRemotePreferences(DemoXposedConfig.PREFS_GROUP)
            val map = prefsBundle?.getSerializable(DemoXposedConfig.KEY_PREFS_MAP) as? Map<*, *>
            val customEnabled = map?.get(DemoXposedConfig.KEY_CUSTOM_BANNER_ENABLED) as? Boolean ?: false
            val customText = (map?.get(DemoXposedConfig.KEY_CUSTOM_BANNER_TEXT) as? String)
                ?.takeIf { it.isNotBlank() }
                ?: DemoXposedConfig.CUSTOM_HOOKED_BANNER
            DemoServiceSnapshot(
                isConnected = true,
                frameworkName = svc.frameworkName.orEmpty(),
                frameworkVersion = svc.frameworkVersion.orEmpty(),
                apiVersion = svc.apiVersion,
                scopes = svc.scope.orEmpty(),
                customBannerEnabled = customEnabled,
                customBannerText = customText,
            )
        }.getOrElse {
            DemoServiceSnapshot(isConnected = false)
        }
    }

    fun saveBannerPreference(enabled: Boolean, customText: String): Boolean {
        val svc = mutableService.value ?: return false
        val updates = HashMap<String, Any>().apply {
            put(DemoXposedConfig.KEY_CUSTOM_BANNER_ENABLED, enabled)
            put(
                DemoXposedConfig.KEY_CUSTOM_BANNER_TEXT,
                customText.trim().ifBlank { DemoXposedConfig.CUSTOM_HOOKED_BANNER },
            )
        }
        val payload = Bundle().apply {
            putSerializable(DemoXposedConfig.KEY_PREFS_PUT, updates)
        }
        return runCatching {
            svc.updateRemotePreferences(DemoXposedConfig.PREFS_GROUP, payload)
            true
        }.getOrDefault(false)
    }
}
