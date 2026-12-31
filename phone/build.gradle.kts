plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.bryandebaun.visomega"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.bryandebaun.visomega"
        // Health Connect is part of the system from Android 14.
        minSdk = 34
        targetSdk = 36
        val versionNumber: Int by rootProject.extra
        versionCode = versionNumber
        versionName = "0.1.$versionNumber"
    }
    // Every update has to be signed with the key the installed apps have. See "Update the apps".
    providers.gradleProperty("visOmega.keystore").orNull?.let { key ->
        signingConfigs.getByName("debug") { storeFile = file(key) }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":client"))
    implementation(libs.work.runtime)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.health.connect)
    implementation(libs.play.wearable)
    testImplementation(libs.junit)
}
