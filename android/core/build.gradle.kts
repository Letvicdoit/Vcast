plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Code shared by the Vcast phone app (screen casting) and Vcast Camera: the Vcast protocol,
// receiver discovery / connection, and the H.264 + AAC encoders. Packages keep their
// com.vcast.sender.* names.
android {
    namespace = "com.vcast.core"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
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
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
