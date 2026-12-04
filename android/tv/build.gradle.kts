plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signed exactly like the phone app (see app/build.gradle.kts): a private keystore can be
// supplied through the environment (CI secrets); without one, both debug and release builds
// use the debug keystore committed at app/debug.keystore, so every CI build installs and
// updates over the previous one.
val releaseKeystore: String? = System.getenv("VCAST_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val sharedDebugKeystore = rootProject.file("app/debug.keystore")

val media3Version = "1.5.1"

android {
    namespace = "com.vcast.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vcast.tv"
        minSdk = 25 // Android 7.1: older Fire TV sticks (Fire OS 6)
        targetSdk = 35
        versionCode = System.getenv("VCAST_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = "1.0.0"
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
        // Release lint runs as part of assembleRelease; CI runs `lint` explicitly instead.
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    testImplementation("junit:junit:4.13.2")
}
