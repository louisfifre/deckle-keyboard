plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val chip = providers.gradleProperty("chip").orNull == "true"

android {
    namespace = "local.apps.dictation"
    // 37.2: the current Compose libraries ask for 37.1 or later to compile; the target stays 36.
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "local.apps.dictation"
        minSdk = 34
        targetSdk = 36
        versionCode = 47
        versionName = "0.20.0"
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
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    sourceSets["main"].jniLibs.directories.add("build/rustJniLibs")
    if (chip) {
        sourceSets["main"].jniLibs.directories.add("build/emulatorOnnxRuntime")
        sourceSets["main"].assets.directories.add("build/qualcommNotice")
    }

    packaging { jniLibs { useLegacyPackaging = true } }
}

val onnxRuntime = "1.29.0"
val emulatorOnnxRuntime: Configuration by configurations.creating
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

val minSdk = android.defaultConfig.minSdk
val sdk = androidComponents.sdkComponents.sdkDirectory.get().asFile
val windowsHost = System.getProperty("os.name").startsWith("Windows")
val clangFolder = "$sdk/ndk/${android.ndkVersion}/toolchains/llvm/prebuilt/${if (windowsHost) "windows" else "linux"}-x86_64/bin"

val buildRust = tasks.register("buildRust")
mapOf("aarch64-linux-android" to "arm64-v8a", "x86_64-linux-android" to "x86_64").forEach { (triple, abi) ->
    val buildOne = tasks.register<Exec>("buildRust-$abi") {
        workingDir = rootProject.file("rust")
        commandLine("cargo", "build", "--release", "-p", "dictation-android", "--target", triple)
        environment("CARGO_TARGET_${triple.uppercase().replace('-', '_')}_LINKER", "$clangFolder/$triple$minSdk-clang${if (windowsHost) ".cmd" else ""}")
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
