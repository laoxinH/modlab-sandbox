plugins {
    alias(libs.plugins.modlab.android.feature)
}

android {
    namespace = "com.modlab.sandbox.feature.apps"
}

dependencies {
    implementation(projects.core.data)
}
