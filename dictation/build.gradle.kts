plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The AI chip and the graphics chip of Qualcomm phones run only through Qualcomm's own runtime,
// which is closed. A build carries it only when asked, with -Pchip=true; without it, the APK
// holds free software only and the speech model runs on the processor. A published APK is
// built without it: scripts/publish-release.ps1 refuses one that carries it.
val chip = providers.gradleProperty("chip").orNull == "true"

android {
    namespace = "local.apps.dictation"
    // 37.2: the current Compose libraries ask for 37.1 or later to compile; the target stays 36.
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "local.apps.dictation"
        // Android 14: both phones in question run it or later, and it is the
        // first version where a microphone foreground service is declared as such.
        minSdk = 34
        targetSdk = 36
        versionCode = 26
        versionName = "0.15.1"
        // The ABIs the Rust core is built for; ONNX Runtime's plain build comes with more.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        buildConfigField("boolean", "CHIP", "$chip")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    ndkVersion = "30.0.16248370"

    buildTypes {
        release {
            isMinifyEnabled = false
            // The key of the app installed on the maintainer's phone, the one his machines share as
            // their debug key: Android updates an app only from an APK signed by the same key.
            // scripts/publish-release.ps1 refuses an APK signed by any other.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    sourceSets["main"].jniLibs.directories.add("build/rustJniLibs")
    if (chip) {
        sourceSets["main"].jniLibs.directories.add("build/emulatorOnnxRuntime")
        sourceSets["main"].assets.directories.add("build/qualcommNotice")
    }

    // The native libraries are written out at install, not read from inside the APK: the Rust
    // core loads ONNX Runtime by file path, and the AI chip loads its part of Qualcomm's
    // runtime (the "skel" libraries) the same way, from the folder the app names to it.
    packaging { jniLibs { useLegacyPackaging = true } }
}

// ONNX Runtime runs the speech model: its plain build, for the phone and the emulator alike.
// With the chip asked for, the phone takes its build with Qualcomm's QNN provider instead,
// which brings Qualcomm's runtime for the AI chip (com.qualcomm.qti:qnn-runtime); it exists
// for arm64 only, so the emulator (x86_64) takes the plain build's library, copied beside the Rust core.
val onnxRuntime = "1.29.0"
val emulatorOnnxRuntime: Configuration by configurations.creating
// Qualcomm's runtime again, only to read its notice and license out of its archive: its terms
// forbid removing them, and the APK packaging leaves them behind. The version is the one
// onnxruntime-android-qnn depends on: raise the two together.
val qualcommRuntime: Configuration by configurations.creating


dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    if (chip) {
        implementation("com.microsoft.onnxruntime:onnxruntime-android-qnn:$onnxRuntime")
        emulatorOnnxRuntime("com.microsoft.onnxruntime:onnxruntime-android:$onnxRuntime@aar")
        qualcommRuntime("com.qualcomm.qti:qnn-runtime:2.42.0@aar")
    } else {
        implementation("com.microsoft.onnxruntime:onnxruntime-android:$onnxRuntime")
    }
}

// The Rust core (rust/dictation-android) is built for each ABI the APK carries, with the NDK's
// clang as linker, and its library is copied where the APK packaging looks for native libraries.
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
if (chip) {
    val copyEmulatorOnnxRuntime = tasks.register<Copy>("copyEmulatorOnnxRuntime") {
        from(zipTree(emulatorOnnxRuntime.singleFile)) { include("jni/x86_64/libonnxruntime.so") }
        eachFile { path = name }
        includeEmptyDirs = false
        into(layout.buildDirectory.dir("emulatorOnnxRuntime/x86_64"))
    }
    val copyQualcommNotice = tasks.register<Copy>("copyQualcommNotice") {
        from(zipTree(qualcommRuntime.singleFile)) { include("NOTICE.txt", "LICENSE.pdf") }
        into(layout.buildDirectory.dir("qualcommNotice/licenses/qualcomm"))
    }
    buildRust { dependsOn(copyEmulatorOnnxRuntime, copyQualcommNotice) }
}
tasks.named("preBuild") { dependsOn(buildRust) }
