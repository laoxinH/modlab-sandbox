package com.modlab.sandbox.core.data.mapper

import com.modlab.sandbox.core.data.local.entity.ModuleScopeEntity
import com.modlab.sandbox.core.data.local.entity.VirtualAppEntity
import com.modlab.sandbox.core.data.local.entity.XposedModuleEntity
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule

fun VirtualAppEntity.toDomain(isRunning: Boolean = false): VirtualApp = VirtualApp(
    packageName = packageName,
    label = label,
    versionName = versionName,
    versionCode = versionCode,
    userId = userId,
    isRunning = isRunning,
    displayAlias = displayAlias,
)

fun VirtualApp.toEntity(installedAtMs: Long = 0L): VirtualAppEntity = VirtualAppEntity(
    packageName = packageName,
    userId = userId,
    label = label,
    versionName = versionName,
    versionCode = versionCode,
    installedAtMs = installedAtMs,
    displayAlias = displayAlias,
)

fun XposedModuleEntity.toDomain(): XposedModule = XposedModule(
    packageName = packageName,
    name = name,
    versionName = versionName,
    apiVersion = apiVersion,
    source = parseModuleSource(source),
    apkPath = apkPath,
    isEnabled = isEnabled,
    defaultScopes = decodeScopeList(defaultScopes),
    staticScope = staticScope,
    settingsActivityClassName = settingsActivity?.takeIf { it.isNotBlank() },
    hasXposedServiceProvider = hasXposedService,
)

fun XposedModule.toEntity(updatedAtMs: Long = 0L): XposedModuleEntity = XposedModuleEntity(
    packageName = packageName,
    name = name,
    versionName = versionName,
    apiVersion = apiVersion,
    source = source.name,
    apkPath = apkPath,
    isEnabled = isEnabled,
    updatedAtMs = updatedAtMs,
    defaultScopes = encodeScopeList(defaultScopes),
    staticScope = staticScope,
    settingsActivity = settingsActivityClassName?.takeIf { it.isNotBlank() },
    hasXposedService = hasXposedServiceProvider,
)

private fun encodeScopeList(scopes: List<String>): String =
    scopes.map(String::trim).filter(String::isNotEmpty).distinct().joinToString("\n")

private fun decodeScopeList(raw: String): List<String> = if (raw.isBlank()) {
    emptyList()
} else {
    raw.lineSequence().map(
        String::trim,
    ).filter(String::isNotEmpty).distinct().toList()
}

fun ModuleScopeEntity.toDomain(): ModuleScope = ModuleScope(
    modulePackageName = modulePackageName,
    targetPackageName = targetPackageName,
    userId = userId,
)

fun ModuleScope.toEntity(): ModuleScopeEntity = ModuleScopeEntity(
    modulePackageName = modulePackageName,
    targetPackageName = targetPackageName,
    userId = userId,
)

private fun parseModuleSource(raw: String): ModuleSource =
    ModuleSource.entries.firstOrNull { it.name == raw } ?: ModuleSource.LOCAL_IMPORTED
