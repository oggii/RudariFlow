import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.rudariflow.voice"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rudariflow.voice"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Speech: sherpa-onnx 2.0.4 from its GitHub release, fetched by scripts/setup-android.ps1
    // (sha256 1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc); not committed.
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    // Correction benchmark only, until the correction is built on it.
    debugImplementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
}
