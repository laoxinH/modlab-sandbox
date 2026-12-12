import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
}

group = "com.modlab.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

dependencies {
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.compose.gradlePlugin)
    compileOnly(libs.ksp.gradlePlugin)
    compileOnly(libs.hilt.gradlePlugin)
    compileOnly(libs.spotless.gradlePlugin)
    compileOnly(libs.detekt.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "modlab.android.application"
            implementationClass = "com.modlab.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "modlab.android.library"
            implementationClass = "com.modlab.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("androidCompose") {
            id = "modlab.android.compose"
            implementationClass = "com.modlab.buildlogic.AndroidComposeConventionPlugin"
        }
        register("androidFeature") {
            id = "modlab.android.feature"
            implementationClass = "com.modlab.buildlogic.AndroidFeatureConventionPlugin"
        }
        register("androidHilt") {
            id = "modlab.android.hilt"
            implementationClass = "com.modlab.buildlogic.AndroidHiltConventionPlugin"
        }
        register("jvmLibrary") {
            id = "modlab.jvm.library"
            implementationClass = "com.modlab.buildlogic.JvmLibraryConventionPlugin"
        }
        register("qualityGate") {
            id = "modlab.quality.gate"
            implementationClass = "com.modlab.buildlogic.QualityGateConventionPlugin"
        }
        register("stubManifest") {
            id = "modlab.stub.manifest"
            implementationClass = "com.modlab.buildlogic.StubManifestGeneratorPlugin"
        }
    }
}
