plugins {
    alias(libs.plugins.modlab.android.application)
}

android {
    namespace = "com.modlab.sample.xposedmodule"

    defaultConfig {
        applicationId = "com.modlab.sample.xposedmodule"
        versionCode = 1
        versionName = "1.0.0"
    }
}

dependencies {
    implementation(projects.sdk.hookDsl)
    compileOnly(libs.libxposed.api)
    testImplementation(libs.libxposed.api)
}
