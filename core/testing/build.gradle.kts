plugins {
    alias(libs.plugins.modlab.android.library)
}

android {
    namespace = "com.modlab.sandbox.core.testing"
}

dependencies {
    api(projects.core.model)
    api(projects.core.error)
    api(projects.core.common)
    api(projects.engine.api)
    api(libs.kotlinx.coroutines.test)
    api(libs.turbine)
}
