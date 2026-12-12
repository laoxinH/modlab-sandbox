package com.modlab.sandbox.engine.xposed

import android.app.AppComponentFactory
import android.content.pm.ApplicationInfo
import io.github.libxposed.api.XposedModuleInterface

internal class ModLabModuleLoadedParam(private val systemServer: Boolean, private val processName: String) :
    XposedModuleInterface.ModuleLoadedParam {
    override fun isSystemServer(): Boolean = systemServer

    override fun getProcessName(): String = processName
}

internal open class ModLabPackageLoadedParam(
    private val packageName: String,
    private val appInfo: ApplicationInfo,
    private val firstPackage: Boolean,
    private val defaultClassLoader: ClassLoader,
) : XposedModuleInterface.PackageLoadedParam {
    override fun getPackageName(): String = packageName

    override fun getApplicationInfo(): ApplicationInfo = appInfo

    override fun isFirstPackage(): Boolean = firstPackage

    override fun getDefaultClassLoader(): ClassLoader = defaultClassLoader
}

internal class ModLabPackageReadyParam(
    packageName: String,
    appInfo: ApplicationInfo,
    firstPackage: Boolean,
    defaultClassLoader: ClassLoader,
    private val readyClassLoader: ClassLoader,
    private val componentFactory: AppComponentFactory,
) : ModLabPackageLoadedParam(packageName, appInfo, firstPackage, defaultClassLoader),
    XposedModuleInterface.PackageReadyParam {
    override fun getClassLoader(): ClassLoader = readyClassLoader

    override fun getAppComponentFactory(): AppComponentFactory = componentFactory
}
