import java.util.Properties

plugins {
    alias(libs.plugins.modlab.android.application)
    alias(libs.plugins.modlab.android.compose)
    alias(libs.plugins.modlab.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

val localProperties =
    Properties().apply {
        val file = rootProject.file("local.properties")
        if (file.isFile) {
            file.inputStream().use(::load)
        }
    }

fun resolveSigningProperty(key: String): String? =
    localProperties.getProperty(key)?.takeIf { it.isNotBlank() }
        ?: System.getenv(key)?.takeIf { it.isNotBlank() }

android {
    namespace = "com.modlab.sandbox"

    defaultConfig {
        applicationId = "com.modlab.sandbox"
        versionCode = 151
        versionName = "1.5.1"
    }

    val keystorePath =
        resolveSigningProperty("MODLAB_SIGNING_STORE_FILE")
            ?: resolveSigningProperty("MODLAB_KEYSTORE_PATH")
    val keystorePassword =
        resolveSigningProperty("MODLAB_SIGNING_STORE_PASSWORD")
            ?: resolveSigningProperty("MODLAB_KEYSTORE_PASSWORD")
    val keyAliasName =
        resolveSigningProperty("MODLAB_SIGNING_KEY_ALIAS")
            ?: resolveSigningProperty("MODLAB_KEY_ALIAS")
    val keyPasswordValue =
        resolveSigningProperty("MODLAB_SIGNING_KEY_PASSWORD")
            ?: resolveSigningProperty("MODLAB_KEY_PASSWORD")
    val hasReleaseSigning =
        keystorePath != null &&
            keystorePassword != null &&
            keyAliasName != null &&
            keyPasswordValue != null &&
            file(keystorePath).isFile

    val signDebugWithRelease =
        resolveSigningProperty("MODLAB_SIGN_DEBUG_WITH_RELEASE")?.equals("false", ignoreCase = true) != true

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                keyAlias = keyAliasName
                keyPassword = keyPasswordValue
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (hasReleaseSigning && signDebugWithRelease) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        create("releaseVerify") {
            initWith(getByName("release"))
            signingConfig =
                if (hasReleaseSigning) {
                    signingConfigs.getByName("release")
                } else {
                    signingConfigs.getByName("debug")
                }
            matchingFallbacks += listOf("release")
        }
    }
    packaging {
        jniLibs {
            excludes += "**/libmodlab_guest_shadowhook_shim.so"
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
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(projects.core.testing)
    testImplementation(libs.turbine)
}
