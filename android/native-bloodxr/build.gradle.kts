plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.bloodaura.bloodxr"
    compileSdk = 36

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            // XREAL Aura's Snapdragon Reality Elite is 64-bit ARM.
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-fexceptions", "-frtti")
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    buildTypes {
        debug {
            // For the emulator. Its copies of the worlds are in src/debug/jniLibs.
            ndk { abiFilters += "x86_64" }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = false
        // The OpenXR loader brings its headers and library this way.
        prefab = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
            // libblood_aura_xr.so may also be dropped into the app by build-xr.mjs --android.
            pickFirsts += listOf("**/libblood_aura_xr.so")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":core-xr"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.openxr.loader)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.test.junit)
}
