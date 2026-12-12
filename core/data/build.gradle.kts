plugins {
    alias(libs.plugins.modlab.android.library)
    alias(libs.plugins.modlab.android.hilt)
}

android {
    namespace = "com.modlab.sandbox.core.data"
}

dependencies {
    api(projects.core.model)
    api(projects.core.error)
    implementation(projects.core.common)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.turbine)
}
