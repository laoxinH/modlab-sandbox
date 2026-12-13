package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.binder.proxies.VirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves explicit and implicit virtual components (Activity / Service / Receiver / Provider)
 * against [VirtualPackageStore] without requiring Android Framework calls during unit tests.
 */
@Singleton
class VirtualComponentResolver @Inject constructor(private val packageStore: VirtualPackageStore) {
    fun resolveComponent(
        packageName: String,
        className: String,
        kind: VirtualComponentKind? = null,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): VirtualComponentRecord? {
        val pkg = packageStore.get(packageName, userId) ?: return null
        val normalized = AndroidApkPackageParser.normalizeClassName(packageName, className)
        return pkg.components.firstOrNull { component ->
            component.className == normalized && (kind == null || component.kind == kind)
        }
    }

    fun resolveLauncherActivity(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<VirtualComponentRecord> {
        val pkgResult = packageStore.requirePackage(packageName, userId)
        if (pkgResult is AppResult.Failure) return pkgResult
        val pkg = (pkgResult as AppResult.Success).data
        val activities = pkg.components.filter { it.kind == VirtualComponentKind.ACTIVITY }
        val isLauncher: (VirtualComponentRecord) -> Boolean = { component ->
            component.intentFilters.any { filter ->
                ACTION_MAIN in filter.actions && CATEGORY_LAUNCHER in filter.categories
            }
        }
        val launcher = activities.firstOrNull { it.enabled && isLauncher(it) }
            ?: activities.firstOrNull(isLauncher)
            ?: activities.firstOrNull { it.enabled }
            ?: activities.firstOrNull()
        return if (launcher != null) {
            AppResult.Success(launcher)
        } else {
            AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_NO_LAUNCHABLE_ACTIVITY,
                    message = "No launchable Activity declared for virtual package '$packageName'",
                    context = mapOf("userId" to userId.toString()),
                ),
            )
        }
    }

    fun resolveByQuery(
        query: VirtualIntentQuery,
        kind: VirtualComponentKind,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): List<VirtualComponentRecord> {
        if (!query.packageName.isNullOrBlank() && !query.className.isNullOrBlank()) {
            val explicit = resolveComponent(query.packageName, query.className, kind, userId)
            return listOfNotNull(explicit)
        }
        val candidates = if (!query.packageName.isNullOrBlank()) {
            listOfNotNull(packageStore.get(query.packageName, userId))
        } else {
            packageStore.listPackages(userId)
        }
        return candidates
            .flatMap { it.components }
            .filter { component ->
                component.kind == kind && matchesQuery(component, query)
            }
    }

    fun resolveProviderByAuthority(
        authority: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): VirtualComponentRecord? {
        if (authority.isBlank()) return null
        return packageStore.listPackages(userId)
            .flatMap { it.components }
            .firstOrNull { component ->
                component.kind == VirtualComponentKind.PROVIDER && authority in component.authorities
            }
    }

    fun asBinderDelegate(
        pathLayout: SandboxPathLayout? = null,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): VirtualPackageDelegate = SandboxVirtualPackageDelegate(packageStore, this, pathLayout, userId)

    private fun matchesQuery(component: VirtualComponentRecord, query: VirtualIntentQuery): Boolean {
        if (component.intentFilters.isEmpty()) return false
        return component.intentFilters.any { filter ->
            matchesAction(filter, query.action) &&
                matchesCategories(filter, query.categories) &&
                matchesData(filter, query)
        }
    }

    private fun matchesAction(filter: VirtualIntentFilter, action: String?): Boolean =
        action == null || action in filter.actions

    private fun matchesCategories(filter: VirtualIntentFilter, categories: Set<String>): Boolean =
        categories.isEmpty() || categories.all { it in filter.categories }

    private fun matchesData(filter: VirtualIntentFilter, query: VirtualIntentQuery): Boolean {
        val schemeOk = query.scheme == null || filter.schemes.isEmpty() || query.scheme in filter.schemes
        val mimeOk = query.mimeType == null || filter.mimeTypes.isEmpty() || query.mimeType in filter.mimeTypes
        val authOk = query.authority == null || filter.authorities.isEmpty() || query.authority in filter.authorities
        return schemeOk && mimeOk && authOk
    }

    companion object {
        const val ACTION_MAIN = "android.intent.action.MAIN"
        const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"
        const val CODE_NO_LAUNCHABLE_ACTIVITY = "ENG_PKG_NO_LAUNCHER"
    }
}
