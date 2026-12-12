package com.modlab.buildlogic

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

internal fun Project.configureKotlinAndroid(commonExtension: CommonExtension) {
    commonExtension.apply {
        compileSdk {
            version = release(ProjectConfig.COMPILE_SDK) {
                minorApiLevel = ProjectConfig.COMPILE_SDK_MINOR
            }
        }

        defaultConfig.minSdk = ProjectConfig.MIN_SDK
        defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        compileOptions.sourceCompatibility = ProjectConfig.JAVA_VERSION
        compileOptions.targetCompatibility = ProjectConfig.JAVA_VERSION

        testOptions.unitTests.all { test ->
            test.useJUnitPlatform()
        }

        lint.abortOnError = true
        lint.warningsAsErrors = false
        lint.checkReleaseBuilds = false
        lint.disable += setOf("GradleDependency", "NewerVersionAvailable")
    }

    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
            freeCompilerArgs.addAll(
                "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            )
        }
    }

    dependencies {
        add("testImplementation", platform(libs.findLibrary("junit5-bom").get()))
        add("testImplementation", libs.findLibrary("junit5-jupiter").get())
        add("testRuntimeOnly", libs.findLibrary("junit5-platform-launcher").get())
        add("testImplementation", libs.findLibrary("mockk").get())
        add("testImplementation", libs.findLibrary("kotlinx-coroutines-test").get())
    }
}
