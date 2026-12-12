plugins {
    alias(libs.plugins.modlab.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.modlab.sandbox.engine.stealth"
}

dependencies {
    api(projects.core.model)
    api(projects.core.error)
    implementation(projects.core.common)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit5.bom))
    testImplementation(libs.junit5.jupiter)
    testRuntimeOnly(libs.junit5.platform.launcher)
    testImplementation(libs.mockk)
}
