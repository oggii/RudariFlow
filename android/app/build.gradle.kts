import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.rudariflow.voice"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.rudariflow.voice"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                // whisper.cpp is always built optimised, also in debug builds:
                // an -O0 whisper is unusably slow and benchmarks would lie.
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DANDROID_STL=c++_static",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                )
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    androidResources {
        // The model is read straight from the APK: keep it uncompressed.
        noCompress += "bin"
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
    // Benchmark gate: debug builds only. They become `implementation`
    // when the engines are built on them.
    debugImplementation("com.google.mediapipe:tasks-audio:1.4.0")
    debugImplementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
    // Second measurement round: sherpa-onnx 2.0.4 from its GitHub release
    // (https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.4, sha256
    // 1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc); not committed.
    debugImplementation(files("libs/sherpa-onnx-2.0.4.aar"))
}
