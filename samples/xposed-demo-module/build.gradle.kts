plugins {
    alias(libs.plugins.modlab.android.application)
    alias(libs.plugins.modlab.android.compose)
}

android {
    namespace = "com.modlab.sample.xposedmodule"

    defaultConfig {
        applicationId = "com.modlab.sample.xposedmodule"
        versionCode = 2
        versionName = "1.1.0"
    }
}

dependencies {
    implementation(projects.sdk.hookDsl)
    implementation(libs.libxposed.service.iface)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    compileOnly(libs.libxposed.api)
    testImplementation(libs.libxposed.api)
}
