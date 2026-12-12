plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.detekt) apply false
}

val verifyAll = tasks.register("verifyAll") {
    group = "verification"
    description = "Runs spotlessCheck, detekt, lintDebug, and JVM unit tests across all modules."
}

gradle.projectsEvaluated {
    verifyAll.configure {
        subprojects.forEach { sub ->
            sub.tasks.findByName("spotlessCheck")?.let { dependsOn(it) }
            sub.tasks.findByName("detekt")?.let { dependsOn(it) }
            sub.tasks.findByName("lintDebug")?.let { dependsOn(it) }
            val unitTestTask = sub.tasks.findByName("testDebugUnitTest") ?: sub.tasks.findByName("test")
            unitTestTask?.let { dependsOn(it) }
        }
    }
}
