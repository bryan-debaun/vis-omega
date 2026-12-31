plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.bryandebaun.visomega.watch"
    compileSdk = 37
    defaultConfig {
        // The phone and the watch can only talk when this and the signing key are the same in both.
        applicationId = "dev.bryandebaun.visomega"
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
    implementation(libs.play.wearable)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.ongoing)
    implementation(libs.wear)
    testImplementation(libs.junit)
}
