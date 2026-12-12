plugins {
    alias(libs.plugins.modlab.android.application)
    alias(libs.plugins.modlab.android.compose)
    alias(libs.plugins.modlab.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.modlab.sandbox"

    defaultConfig {
        applicationId = "com.modlab.sandbox"
        versionCode = 1
        versionName = "0.1.0-alpha01"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.error)
    implementation(projects.core.common)
    implementation(projects.core.data)
    implementation(projects.core.designsystem)

    implementation(projects.engine.api)
    implementation(projects.engine.sandbox)

    implementation(projects.feature.apps)
    implementation(projects.feature.modules)
    implementation(projects.feature.diagnostics)
    implementation(projects.feature.settings)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(projects.core.testing)
    testImplementation(libs.turbine)
}
