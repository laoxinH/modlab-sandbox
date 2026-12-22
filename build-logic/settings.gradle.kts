dependencyResolutionManagement {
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
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"
include(":convention")
