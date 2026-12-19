plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.moesaivoice"
    compileSdk = 34
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.example.moesaivoice"
        minSdk = 24
        targetSdk = 34
        versionCode = 3
        versionName = "1.1.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildFeatures {
        viewBinding = true
    }

    // Build the OpenJTalk JNI bridge into lib/arm64-v8a/ for the VITS frontend.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
}
