plugins {
    id("com.android.application")
}

android {
    namespace = "local.apps.dictation"
    compileSdk = 36

    defaultConfig {
        applicationId = "local.apps.dictation"
        // Android 14: both phones in question run it or later, and it is the
        // first version where a microphone foreground service is declared as such.
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    ndkVersion = "30.0.16248370"

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    sourceSets["main"].jniLibs.directories.add("build/rustJniLibs")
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
tasks.named("preBuild") { dependsOn(buildRust) }
