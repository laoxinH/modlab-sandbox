plugins {
    alias(libs.plugins.modlab.android.library)
    alias(libs.plugins.modlab.android.hilt)
    alias(libs.plugins.modlab.stub.manifest)
}

android {
    namespace = "com.modlab.sandbox.engine.sandbox"
}

dependencies {
    api(projects.engine.api)
    implementation(projects.engine.binder)
    implementation(projects.engine.nativeIo)
    implementation(projects.engine.xposed)
    implementation(projects.core.common)
}
