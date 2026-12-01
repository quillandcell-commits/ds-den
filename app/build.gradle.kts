plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.quillandcell.dsden"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.quillandcell.dsden"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.2.0"

        ndk {
            // arm64 = real phones; x86_64 = the Android Studio emulator
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

dependencies {
    // Archive support for game imports. The UI itself uses only the Android framework.
    // No .rar support: junrar, the usual RAR library, uses the UnRAR license, which
    // can't be combined with melonDS's GPLv3.
    implementation("org.apache.commons:commons-compress:1.28.0")     // .7z
    implementation("org.tukaani:xz:1.10")                            // LZMA/LZMA2 used inside .7z
}
