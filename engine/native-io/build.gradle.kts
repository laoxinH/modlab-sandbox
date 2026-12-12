plugins {
    alias(libs.plugins.modlab.android.library)
}

val pltBackend = (findProperty("modlab.pltBackend") as? String)?.uppercase() ?: "LSPLT"

android {
    namespace = "com.modlab.sandbox.engine.nativeio"

    buildFeatures {
        prefab = pltBackend == "BYTEHOOK"
    }

    defaultConfig {
        externalNativeBuild {
            cmake {
                cppFlags("-std=c++20", "-fvisibility=hidden")
                arguments("-DANDROID_STL=c++_static", "-DMODLAB_PLT_BACKEND=$pltBackend")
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
    if (pltBackend == "BYTEHOOK") {
        implementation(libs.bytedance.bytehook)
    }
}
