plugins {
    alias(libs.plugins.modlab.android.feature)
}

android {
    namespace = "com.modlab.sandbox.feature.settings"
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.data)
}
