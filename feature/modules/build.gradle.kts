plugins {
    alias(libs.plugins.modlab.android.feature)
}

android {
    namespace = "com.modlab.sandbox.feature.modules"
}

dependencies {
    implementation(projects.core.data)
}
