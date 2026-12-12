plugins {
    alias(libs.plugins.modlab.jvm.library)
}

dependencies {
    api(projects.core.model)
    api(projects.core.error)
    api(libs.kotlinx.coroutines.core)
}
