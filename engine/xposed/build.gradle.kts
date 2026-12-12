plugins {
    alias(libs.plugins.modlab.android.library)
}

android {
    namespace = "com.modlab.sandbox.engine.xposed"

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
}

dependencies {
    api(projects.core.model)
    api(projects.core.error)
    implementation(projects.core.common)
    implementation(libs.lsposed.lsplant.standalone)
    api(libs.libxposed.api)
}
