plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Vcast Camera: sends a phone camera + microphone to the OBS Vcast receiver.
// Signed exactly like the phone app (see app/build.gradle.kts): a private keystore can be
// supplied through the environment (CI secrets); without one, debug and release builds use
// the debug keystore committed at app/debug.keystore.
val releaseKeystore: String? = System.getenv("VCAST_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val sharedDebugKeystore = rootProject.file("app/debug.keystore")

android {
    namespace = "com.vcast.camera"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vcast.camera"
        minSdk = 26
        targetSdk = 35
        versionCode = System.getenv("VCAST_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = "1.0.2" // same as the Vcast phone app
    }

    signingConfigs {
        getByName("debug") {
            storeFile = sharedDebugKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            if (releaseKeystore != null) {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("VCAST_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VCAST_KEY_ALIAS")
                keyPassword = System.getenv("VCAST_KEY_PASSWORD") ?: System.getenv("VCAST_KEYSTORE_PASSWORD")
            } else {
                storeFile = sharedDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2")
}
