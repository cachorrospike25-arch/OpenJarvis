import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.openjarvis.jarvis"
    compileSdk = 36
    ndkVersion = "29.0.14206865"

    defaultConfig {
        // Same id as the Claude version: installing this one replaces it.
        applicationId = "com.openjarvis.jarvis"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "4.2"

        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += "-DCMAKE_BUILD_TYPE=Release"
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildTypes {
        release {
            // R8: the Anthropic SDK is big; this keeps only what the app uses.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal sideloaded app: signed with the local debug key, the
            // same key as version 1.x, so it installs as an update.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // llama.cpp picks the CPU backend from files at run time.
        jniLibs { useLegacyPackaging = true }
    }

    // All signature schemes: some installers and older tools only check the first one.
    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    // Models are stored as they are (already compressed / mapped from disk).
    androidResources { noCompress += listOf("onnx", "gguf", "zip") }

    // "IA já instalada": gradle assembleRelease -Pembutir puts the light model and
    // the Portuguese voice (downloaded by scripts/baixar-ia-embutida.sh) inside the APK.
    if (project.hasProperty("embutir")) {
        sourceSets { getByName("main") { assets.srcDir("../embutido") } }
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // Offline speech recognition (Apache 2.0).
    implementation("com.alphacephei:vosk-android:0.3.75")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    // Wake word models run on ONNX Runtime (MIT).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    // Claude (optional brain, only when the user adds an API key): official Anthropic SDK.
    implementation("com.anthropic:anthropic-java:3.16.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    // Desktop ONNX Runtime, to test the wake word on the computer.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
}
