package com.modlab.sandbox.engine.stealth.pm

import com.modlab.sandbox.core.model.StealthPolicy

/**
 * Pure-JVM package visibility and installer spoofing filter for `PackageManagerProxy`.
 *
 * When [StealthPolicy.isPackageHidingActive] is true, hides the sandbox host package and any
 * discovered Xposed module packages (while never hiding the active guest package from itself)
 * and rewrites installer attribution to [StealthPolicy.spoofedInstallerPackage].
 */
class StealthPackageFilter(
    val policy: StealthPolicy,
    val hostPackageName: String,
    xposedModulePackages: Collection<String> = emptySet(),
    val guestPackageName: String? = null,
) {
    private val hiddenPackages: Set<String> = buildSet {
        val trimmedHost = hostPackageName.trim()
        if (trimmedHost.isNotEmpty()) {
            add(trimmedHost)
        }
        xposedModulePackages.forEach { pkg ->
            val trimmed = pkg.trim()
            if (trimmed.isNotEmpty()) {
                add(trimmed)
            }
        }
        val trimmedGuest = guestPackageName?.trim()
        if (!trimmedGuest.isNullOrEmpty()) {
            remove(trimmedGuest)
        }
    }

    fun shouldHidePackage(queriedPackage: String): Boolean =
        policy.isPackageHidingActive && queriedPackage in hiddenPackages

    fun resolveInstallerPackage(defaultInstaller: String): String = if (policy.isPackageHidingActive) {
        policy.spoofedInstallerPackage.trim().ifEmpty { StealthPolicy.DEFAULT_INSTALLER_PACKAGE }
    } else {
        defaultInstaller
    }

    fun filterPackageNames(packages: Collection<String>): List<String> = if (policy.isPackageHidingActive) {
        packages.filterNot(::shouldHidePackage)
    } else {
        packages.toList()
    }

    fun hiddenPackageSet(): Set<String> = if (policy.isPackageHidingActive) hiddenPackages else emptySet()
}
