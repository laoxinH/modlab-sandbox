plugins {
    alias(libs.plugins.modlab.android.application)
    alias(libs.plugins.modlab.android.compose)
}

android {
    namespace = "com.modlab.sample.guest"

    defaultConfig {
        applicationId = "com.modlab.sample.guest"
        versionCode = (project.findProperty("guestDemoVersionCode") as? String)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("guestDemoVersionName") as? String) ?: "1.0.0"
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
}
