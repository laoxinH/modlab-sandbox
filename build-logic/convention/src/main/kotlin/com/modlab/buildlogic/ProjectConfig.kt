package com.modlab.buildlogic

import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

internal object ProjectConfig {
    const val COMPILE_SDK = 37
    const val COMPILE_SDK_MINOR = 1
    const val MIN_SDK = 35
    const val TARGET_SDK = 35
    const val NDK_VERSION = "26.1.10909125"
    const val CMAKE_VERSION = "3.22.1"
    const val STUB_SLOT_COUNT = 16
    const val STUB_LANE_COUNT = 4
    const val ISOLATED_SLOT_COUNT = 4
    val JAVA_VERSION: JavaVersion = JavaVersion.VERSION_21
    val ABI_FILTERS: Set<String> = setOf("arm64-v8a")
}

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")
