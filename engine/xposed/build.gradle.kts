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
                arguments("-DANDROID_STL=c++_static")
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
            excludes += listOf("**/libshadowhook.so", "**/libshadowhook_nothing.so", "**/libxdl.so")
        }
    }
}

dependencies {
    api(projects.core.model)
    api(projects.core.error)
    implementation(projects.core.common)
    implementation(libs.bytedance.shadowhook)
    implementation(libs.hexhacking.xdl)
    implementation(libs.lsposed.lsplant.standalone)
    api(libs.libxposed.api)
    api(libs.libxposed.service.iface)
}
