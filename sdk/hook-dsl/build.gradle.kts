plugins {
    alias(libs.plugins.modlab.android.library)
    `maven-publish`
}

android {
    namespace = "com.modlab.sandbox.sdk.hookdsl"

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

dependencies {
    compileOnly(libs.libxposed.api)
    testImplementation(libs.libxposed.api)
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = "com.modlab.sandbox"
            artifactId = "hook-dsl"
            version = findProperty("modlab.sdkVersion")?.toString() ?: "1.0.0-rc1"

            afterEvaluate {
                from(components["release"])
            }

            pom {
                name.set("ModLab Sandbox Hook DSL")
                description.set(
                    "Zero-dependency Kotlin DSL for libxposed API 102 hook chains and RemotePreferences.",
                )
                url.set("https://github.com/laoxinH/modlab-sandbox")
                licenses {
                    license {
                        name.set("Apache-2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("modlab")
                        name.set("ModLab Contributors")
                    }
                }
                scm {
                    connection.set("scm:git:https://github.com/laoxinH/modlab-sandbox.git")
                    developerConnection.set("scm:git:ssh://github.com/laoxinH/modlab-sandbox.git")
                    url.set("https://github.com/laoxinH/modlab-sandbox")
                }
            }
        }
    }
}
