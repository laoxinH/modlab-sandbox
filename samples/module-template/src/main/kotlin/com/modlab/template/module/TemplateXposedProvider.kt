package com.modlab.template.module

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.service.IXposedService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TemplateServiceState(
    val connected: Boolean = false,
    val frameworkName: String = "",
    val frameworkVersion: String = "",
    val apiVersion: Int = 0,
    val overrideEnabled: Boolean = false,
)

/** In-process holder bridging [TemplateXposedProvider] and [TemplateSettingsActivity]. */
object TemplateServiceBridge {
    private const val KEY_MAP = "map"
    private const val KEY_PUT = "put"
    private val serviceState = MutableStateFlow<IXposedService?>(null)
    val serviceFlow: StateFlow<IXposedService?> = serviceState.asStateFlow()

    fun attach(service: IXposedService?) {
        serviceState.value = service
    }

    @Suppress("DEPRECATION")
    fun readState(): TemplateServiceState {
        val svc = serviceState.value ?: return TemplateServiceState(connected = false)
        return runCatching {
            val bundle = svc.requestRemotePreferences(TemplateHookModule.PREFS_GROUP)
            val map = bundle?.getSerializable(KEY_MAP) as? Map<*, *>
            val enabled = map?.get(TemplateHookModule.KEY_ENABLED) as? Boolean ?: false
            TemplateServiceState(
                connected = true,
                frameworkName = svc.frameworkName.orEmpty(),
                frameworkVersion = svc.frameworkVersion.orEmpty(),
                apiVersion = svc.apiVersion,
                overrideEnabled = enabled,
            )
        }.getOrElse { TemplateServiceState(connected = false) }
    }

    fun saveOverrideEnabled(enabled: Boolean): Boolean {
        val svc = serviceState.value ?: return false
        val updates = hashMapOf<String, Any>(
            TemplateHookModule.KEY_ENABLED to enabled,
            TemplateHookModule.KEY_BANNER to TemplateHookModule.CUSTOM_BANNER,
        )
        val payload = Bundle().apply { putSerializable(KEY_PUT, updates) }
        return runCatching {
            svc.updateRemotePreferences(TemplateHookModule.PREFS_GROUP, payload)
            true
        }.getOrDefault(false)
    }
}

/** Standard `libxposed-service` API 102 handshake provider receiving the framework binder. */
class TemplateXposedProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == IXposedService.SEND_BINDER) {
            val binder = extras?.getBinder(KEY_BINDER)
            val service = binder?.let { IXposedService.Stub.asInterface(it) }
            TemplateServiceBridge.attach(service)
            Log.i(TemplateHookModule.TAG, "TemplateXposedProvider attached IXposedService=${service != null}")
            return Bundle()
        }
        return super.call(method, arg, extras)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0

    companion object {
        private const val KEY_BINDER = "binder"
    }
}
