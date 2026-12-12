plugins {
    alias(libs.plugins.modlab.android.feature)
}

android {
    namespace = "com.modlab.sandbox.feature.diagnostics"
}

dependencies {
    implementation(projects.core.common)
}
