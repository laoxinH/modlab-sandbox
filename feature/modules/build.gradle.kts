plugins {
    alias(libs.plugins.modlab.android.feature)
}

android {
    namespace = "com.modlab.sandbox.feature.modules"
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.data)
    implementation(libs.androidx.activity.compose)
}
