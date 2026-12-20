import com.google.protobuf.gradle.GenerateProtoTask
import com.google.protobuf.gradle.proto

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "dev.bryandebaun.visomega"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.bryandebaun.visomega"
        // Health Connect is part of the system from Android 14.
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1"
    }
    buildFeatures { compose = true }
    // The hub's contract, shared with the hub so the two cannot drift apart.
    sourceSets["main"].proto { srcDir("../proto") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// protoc-gen-connect-kotlin ships as one runnable jar, not one executable per OS, which the
// protobuf plugin cannot fetch by itself. So fetch the jar, and give protoc a script that runs it.
val connectGenerator: Configuration by configurations.creating { isTransitive = false }
val windows = System.getProperty("os.name").startsWith("Windows")
val connectScript = layout.buildDirectory.file(
    if (windows) "protoc-gen-connect-kotlin.bat" else "protoc-gen-connect-kotlin",
)
val writeConnectScript by tasks.registering {
    inputs.files(connectGenerator)
    outputs.file(connectScript)
    doLast {
        val java = File(System.getProperty("java.home"), if (windows) "bin/java.exe" else "bin/java")
        val jar = connectGenerator.singleFile
        connectScript.get().asFile.apply {
            writeText(
                if (windows) "@\"$java\" -jar \"$jar\" %*\r\n"
                else "#!/bin/sh\nexec \"$java\" -jar \"$jar\" \"$@\"\n",
            )
            setExecutable(true)
        }
    }
}
tasks.withType<GenerateProtoTask>().configureEach { dependsOn(writeConnectScript) }

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}" }
    plugins {
        create("connect-kotlin") { path = connectScript.get().asFile.path }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") { option("lite") }
                create("kotlin") { option("lite") }
            }
            task.plugins { create("connect-kotlin") { option("generateCoroutineMethods=true") } }
        }
    }
}

dependencies {
    connectGenerator(libs.connect.generator)
    implementation(libs.protobuf.javalite)
    implementation(libs.protobuf.kotlin.lite)
    implementation(libs.connect.okhttp)
    implementation(libs.connect.javalite)
    implementation(libs.okhttp)
    implementation(libs.work.runtime)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.health.connect)
    testImplementation(libs.junit)
}
