import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

val neuttsAar = file("libs/neutts.aar")
val nativeAbis = if (neuttsAar.isFile) {
    ZipFile(neuttsAar).use { archive ->
        val abis = listOf("arm64-v8a", "x86_64").filter { abi ->
            archive.getEntry("prefab/modules/neutts/libs/android.$abi/libneutts.so") != null
        }
        require("arm64-v8a" in abis) { "neutts.aar needs the arm64-v8a Prefab runtime" }
        abis
    }
} else emptyList()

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
                arguments += "-DNEUTTS_REQUIRED=${if (neuttsAar.isFile) "ON" else "OFF"}"
            }
        }
    }

    buildTypes {
        debug {
            // The upstream default is ARM64 only. Also link the emulator ABI if supplied.
            if ("x86_64" in nativeAbis) ndk { abiFilters += "x86_64" }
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
    // AGP requires a repository dependency to propagate both the Prefab library and its assets.
    // Standard builds use Android speech and keep the deterministic bridge for native tests.
    if (neuttsAar.isFile) {
        implementation("com.neuphonic:neutts:local@aar")
    }

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp.client)

    testImplementation(libs.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
