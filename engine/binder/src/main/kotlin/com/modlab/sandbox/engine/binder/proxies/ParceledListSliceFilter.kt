package com.modlab.sandbox.engine.binder.proxies

import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderReflection

/**
 * Transparently filters both plain [List] and Android's hidden `ParceledListSlice` results
 * returned by `IPackageManager` list and intent-query methods.
 */
object ParceledListSliceFilter {
    private const val PARCELED_LIST_SLICE_CLASS = "android.content.pm.ParceledListSlice"
    private const val PARCELED_LIST_SLICE_SIMPLE_NAME = "ParceledListSlice"
    private const val FIELD_LIST = "mList"
    private const val METHOD_GET_LIST = "getList"

    fun filterHidden(result: Any?, isHidden: (String) -> Boolean): Any? = filter(result) { item ->
        val packageName = extractPackageName(item)
        packageName == null || !isHidden(packageName)
    }

    fun filter(result: Any?, keep: (Any?) -> Boolean): Any? = when {
        result == null -> null
        result is List<*> -> filterList(result, keep)
        isParceledListSlice(result) -> filterParceledListSlice(result, keep)
        else -> result
    }

    fun extractPackageName(item: Any?): String? = when (item) {
        is PackageInfo -> item.packageName
        is ApplicationInfo -> item.packageName
        is ComponentInfo -> item.packageName
        is ResolveInfo -> extractResolveInfoPackage(item)
        is String -> item
        else -> null
    }

    private fun extractResolveInfoPackage(info: ResolveInfo): String? = info.activityInfo?.packageName
        ?: info.serviceInfo?.packageName
        ?: info.providerInfo?.packageName
        ?: info.resolvePackageName

    private fun filterList(list: List<*>, keep: (Any?) -> Boolean): List<*> {
        val filtered = list.filter(keep)
        return if (filtered.size == list.size) list else filtered
    }

    private fun isParceledListSlice(candidate: Any): Boolean {
        val clazz = candidate.javaClass
        return clazz.name == PARCELED_LIST_SLICE_CLASS ||
            clazz.simpleName.endsWith(PARCELED_LIST_SLICE_SIMPLE_NAME)
    }

    private fun filterParceledListSlice(slice: Any, keep: (Any?) -> Boolean): Any {
        val rawList = extractSliceList(slice) ?: return slice
        val filtered = rawList.filter(keep)
        if (filtered.size == rawList.size) return slice
        return rebuildParceledListSlice(slice, filtered)
    }

    private fun extractSliceList(slice: Any): List<*>? {
        val viaMethod = BinderReflection.invokeMethod(
            target = slice,
            clazz = slice.javaClass,
            methodName = METHOD_GET_LIST,
            paramTypes = emptyArray(),
            args = emptyArray(),
            serviceName = PackageManagerProxy.SERVICE_NAME,
        )
        val methodList = (viaMethod as? AppResult.Success)?.data as? List<*>
        if (methodList != null) return methodList
        val viaField = BinderReflection.getFieldValue(
            target = slice,
            clazz = slice.javaClass,
            fieldName = FIELD_LIST,
            serviceName = PackageManagerProxy.SERVICE_NAME,
        )
        return (viaField as? AppResult.Success)?.data as? List<*>
    }

    private fun rebuildParceledListSlice(slice: Any, filtered: List<*>): Any {
        BinderReflection.ensureHiddenApiExempt()
        val listCtor = slice.javaClass.declaredConstructors.firstOrNull {
            it.parameterTypes.contentEquals(arrayOf(List::class.java))
        }
        val reconstructed = listCtor?.let { ctor ->
            runCatching {
                ctor.isAccessible = true
                ctor.newInstance(ArrayList(filtered))
            }.getOrNull()
        }
        if (reconstructed != null) return reconstructed
        BinderReflection.setFieldValue(
            target = slice,
            clazz = slice.javaClass,
            fieldName = FIELD_LIST,
            value = ArrayList(filtered),
            serviceName = PackageManagerProxy.SERVICE_NAME,
        )
        return slice
    }
}
