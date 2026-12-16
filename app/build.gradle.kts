plugins {
    id("com.android.application")
}

android {
    namespace = "net.sandihidayat.nightdl"
    compileSdk = 34

    defaultConfig {
        applicationId = "net.sandihidayat.nightdl"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

// No dependencies at all: pure framework Android + Java. Keeps the APK tiny
// and the build fully offline against the local Maven repo.
dependencies {
}
