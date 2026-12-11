plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "local.apps.dictation"
    // 37.2: the current Compose libraries ask for 37.1 or later to compile; the target stays 36.
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "local.apps.dictation"
        minSdk = 34
        targetSdk = 36
        versionCode = 10
        versionName = "0.8.0"
    }

    buildFeatures { compose = true }

    ndkVersion = "30.0.16248370"

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    sourceSets["main"].jniLibs.directories.add("build/rustJniLibs")
    sourceSets["main"].jniLibs.directories.add("build/emulatorOnnxRuntime")

    // Native libraries are extracted at install: the AI chip loads Qualcomm's skel libraries by file path from the folder the app names.
    packaging { jniLibs { useLegacyPackaging = true } }
}

// ONNX Runtime with Qualcomm's QNN provider exists for arm64 only; the x86_64 emulator takes the plain build's library.
val onnxRuntime = "1.29.0"
val emulatorOnnxRuntime: Configuration by configurations.creating


dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android-qnn:$onnxRuntime")
    emulatorOnnxRuntime("com.microsoft.onnxruntime:onnxruntime-android:$onnxRuntime@aar")
}

val minSdk = android.defaultConfig.minSdk
val sdk = androidComponents.sdkComponents.sdkDirectory.get().asFile
val clangFolder = "$sdk/ndk/${android.ndkVersion}/toolchains/llvm/prebuilt/windows-x86_64/bin"

val buildRust = tasks.register("buildRust")
mapOf("aarch64-linux-android" to "arm64-v8a", "x86_64-linux-android" to "x86_64").forEach { (triple, abi) ->
    val buildOne = tasks.register<Exec>("buildRust-$abi") {
        workingDir = rootProject.file("rust")
        commandLine("cargo", "build", "--release", "-p", "dictation-android", "--target", triple)
        environment("CARGO_TARGET_${triple.uppercase().replace('-', '_')}_LINKER", "$clangFolder/$triple$minSdk-clang.cmd")
        doLast {
            copy {
                from(rootProject.file("rust/target/$triple/release/libdictation.so"))
                into(layout.buildDirectory.dir("rustJniLibs/$abi"))
            }
        }
    }
    buildRust { dependsOn(buildOne) }
}
val copyEmulatorOnnxRuntime = tasks.register<Copy>("copyEmulatorOnnxRuntime") {
    from(zipTree(emulatorOnnxRuntime.singleFile)) { include("jni/x86_64/libonnxruntime.so") }
    eachFile { path = name }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("emulatorOnnxRuntime/x86_64"))
}
buildRust { dependsOn(copyEmulatorOnnxRuntime) }
tasks.named("preBuild") { dependsOn(buildRust) }
