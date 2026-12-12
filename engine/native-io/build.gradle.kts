plugins {
    alias(libs.plugins.modlab.android.library)
}

android {
    namespace = "com.modlab.sandbox.engine.nativeio"

    buildFeatures {
        prefab = true
    }

    defaultConfig {
        externalNativeBuild {
            cmake {
                cppFlags("-std=c++20", "-fvisibility=hidden")
                arguments("-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            excludes += "**/libbytehook.so"
        }
    }
}

dependencies {
    api(projects.core.error)
    implementation(libs.bytedance.bytehook)
}
