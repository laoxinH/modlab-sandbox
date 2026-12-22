pluginManagement {
    includeBuild("build-logic")
    repositories {
        if (!System.getenv("CI").equals("true", ignoreCase = true)) {
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/public") {
                content {
                    excludeGroupByRegex("dev\\.detekt.*")
                }
            }
        }
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        maven(url = rootDir.resolve("third-party/maven-repo")) {
            content {
                includeGroup("org.lsposed.lsplant")
            }
        }
        if (!System.getenv("CI").equals("true", ignoreCase = true)) {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/public") {
                content {
                    excludeGroupByRegex("dev\\.detekt.*")
                }
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "modlab-sandbox"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")

include(":core:model")
include(":core:error")
include(":core:common")
include(":core:data")
include(":core:designsystem")
include(":core:testing")

include(":engine:api")
include(":engine:binder")
include(":engine:native-io")
include(":engine:xposed")
include(":engine:stealth")
include(":engine:sandbox")

include(":feature:apps")
include(":feature:modules")
include(":feature:diagnostics")
include(":feature:settings")

include(":sdk:hook-dsl")

include(":samples:guest-demo")
include(":samples:xposed-demo-module")
include(":samples:module-template")
