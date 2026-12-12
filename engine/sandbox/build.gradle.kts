plugins {
    alias(libs.plugins.modlab.android.library)
    alias(libs.plugins.modlab.android.hilt)
    alias(libs.plugins.modlab.stub.manifest)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.modlab.sandbox.engine.sandbox"
}

dependencies {
    api(projects.engine.api)
    implementation(projects.engine.binder)
    implementation(projects.engine.nativeIo)
    implementation(projects.engine.stealth)
    implementation(projects.engine.xposed)
    implementation(projects.core.common)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.turbine)
}
