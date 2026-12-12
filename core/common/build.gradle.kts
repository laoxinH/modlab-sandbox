plugins {
    alias(libs.plugins.modlab.android.library)
}

android {
    namespace = "com.modlab.sandbox.core.common"
}

dependencies {
    api(projects.core.error)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.coroutines.android)
    implementation(libs.lsposed.hiddenapibypass)
}
