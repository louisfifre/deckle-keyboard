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

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
