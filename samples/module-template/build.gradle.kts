plugins {
    alias(libs.plugins.modlab.android.application)
    alias(libs.plugins.modlab.android.compose)
}

android {
    namespace = "com.modlab.template.module"

    defaultConfig {
        applicationId = "com.modlab.template.module"
        versionCode = 1
        versionName = "1.0.0"
    }
}

dependencies {
    // External projects can replace this line with:
    // implementation("com.modlab.sandbox:hook-dsl:1.0.0-rc1")
    implementation(projects.sdk.hookDsl)
    implementation(libs.libxposed.service.iface)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    compileOnly(libs.libxposed.api)
    testImplementation(libs.libxposed.api)
}
