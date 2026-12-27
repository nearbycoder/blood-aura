plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.bloodaura.neutts"
    compileSdk = 36

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            // NeuTTS Mini 1 on Android ships 64-bit ARM (Snapdragon Reality Elite in XREAL Aura).
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-fexceptions", "-frtti")
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        // Consumes the `neutts` prefab package from libs/neutts.aar when present.
        prefab = true
        buildConfig = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
            // If a host app also drops a NeuTTS AAR, do not fail on duplicate libneutts.so.
            pickFirsts += listOf("**/libneutts.so", "**/libneutts_telemetry.so")
        }
    }
}

dependencies {
    // The gated NeuTTS Mini 1 native runtime is NOT checked into git (NeuTTS Open License 1.1).
    // Build it from github.com/neuphonic/neutts (runtime/scripts/build_android.sh) and drop
    // the resulting neutts.aar into android/native-neutts/libs/. Without it, CMake compiles a
    // deterministic on-device fallback synthesizer so CI and fresh checkouts build green.
    val neuttsAar = file("libs/neutts.aar")
    if (neuttsAar.exists()) {
        implementation(files(neuttsAar))
    }

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation(libs.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
