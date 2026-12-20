plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.bryandebaun.visomega.tv"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.bryandebaun.visomega.tv"
        minSdk = 28
        targetSdk = 34
        versionCode = 1
        versionName = "0.0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation(libs.junit)
}
