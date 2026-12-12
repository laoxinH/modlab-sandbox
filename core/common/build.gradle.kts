plugins {
    alias(libs.plugins.modlab.android.library)
    alias(libs.plugins.modlab.android.hilt)
}

android {
    namespace = "com.modlab.sandbox.core.common"
}

dependencies {
    api(projects.core.error)
    api(projects.core.model)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.coroutines.android)
    implementation(libs.lsposed.hiddenapibypass)
}
