import com.google.protobuf.gradle.GenerateProtoTask
import com.google.protobuf.gradle.proto

// The hub client shared by the phone and TV apps: code generated from the hub's own contract in
// proto/, so neither app can drift from the hub, plus a small Hub class around it.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "dev.bryandebaun.visomega.client"
    compileSdk = 37
    defaultConfig { minSdk = 28 }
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
    api(libs.protobuf.javalite)
    api(libs.protobuf.kotlin.lite)
    api(libs.connect.okhttp)
    implementation(libs.connect.javalite)
    implementation(libs.okhttp)
    testImplementation(libs.junit)
}
