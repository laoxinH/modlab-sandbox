plugins {
    alias(libs.plugins.modlab.android.library)
    alias(libs.plugins.modlab.android.compose)
}

android {
    namespace = "com.modlab.sandbox.core.designsystem"
}

dependencies {
    implementation(projects.core.error)
    api(libs.androidx.compose.material3.adaptive.navigation)
    api(libs.androidx.compose.material.icons)
}
