plugins {
    alias(libs.plugins.modlab.android.library)
}

android {
    namespace = "com.modlab.sandbox.engine.binder"
}

dependencies {
    implementation(projects.core.common)
    api(projects.core.error)
}
