package com.modlab.buildlogic

import com.diffplug.gradle.spotless.SpotlessExtension
import dev.detekt.gradle.extensions.DetektExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class QualityGateConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            with(pluginManager) {
                apply("com.diffplug.spotless")
                apply("dev.detekt")
            }

            val ktlintVersion = libs.findVersion("ktlint").get().requiredVersion

            extensions.configure<SpotlessExtension> {
                kotlin {
                    target("src/**/*.kt")
                    targetExclude("**/build/**/*.kt")
                    ktlint(ktlintVersion)
                        .editorConfigOverride(
                            mapOf(
                                "ktlint_standard_function-naming" to "disabled",
                                "ktlint_standard_filename" to "disabled",
                                "max_line_length" to "120",
                            ),
                        )
                    trimTrailingWhitespace()
                    endWithNewline()
                }
                kotlinGradle {
                    target("*.gradle.kts")
                    ktlint(ktlintVersion)
                    trimTrailingWhitespace()
                    endWithNewline()
                }
            }

            extensions.configure<DetektExtension> {
                buildUponDefaultConfig.set(true)
                allRules.set(false)
                config.setFrom(rootProject.file("config/detekt/detekt.yml"))
                parallel.set(true)
            }
        }
    }
}
