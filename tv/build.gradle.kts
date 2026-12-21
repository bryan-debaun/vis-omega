plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.bryandebaun.visomega.tv"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.bryandebaun.visomega.tv"
        minSdk = 28
        targetSdk = 34
        val versionNumber: Int by rootProject.extra
        versionCode = versionNumber
        versionName = "0.1.$versionNumber"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":client"))
    // Dispatchers.Main. The phone gets it through its AndroidX libraries; the TV has none of those.
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
}
