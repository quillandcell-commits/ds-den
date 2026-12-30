import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.quillandcell.dsden"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.quillandcell.dsden"
        minSdk = 26
        targetSdk = 36 // Google Play requires Android 16 for new apps (since Aug 31, 2026)
        versionCode = 10
        versionName = "1.2.4"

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

    // Two editions from the same code: "full" is DS Den (paid), "lite" is DS Den Lite (free,
    // with power features locked until DS Den is installed). Every fix ships to both.
    flavorDimensions += "edition"
    productFlavors {
        create("full") {
            dimension = "edition"
        }
        create("lite") {
            dimension = "edition"
            applicationIdSuffix = ".lite"
        }
    }
    buildFeatures {
        buildConfig = true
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
        resources {
            // Keep the Apache License 2.0 text and NOTICE files of Apache Commons (7z support) in the app,
            // as that license asks. The LICENSE text is identical in each jar; NOTICE files are combined.
            excludes -= setOf("/META-INF/LICENSE.txt", "/META-INF/NOTICE.txt")
            pickFirsts += "/META-INF/LICENSE.txt"
            merges += "/META-INF/NOTICE.txt"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Archive support for game imports. The UI itself uses only the Android framework.
    // No .rar support: junrar, the usual RAR library, uses the UnRAR license, which
    // can't be combined with melonDS's GPLv3.
    implementation("org.apache.commons:commons-compress:1.28.0")     // .7z
    implementation("org.tukaani:xz:1.10")                            // LZMA/LZMA2 used inside .7z
}
