plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.bloodaura.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.bloodaura.app"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        // A dependency can supply libraries for ABIs that lack the renderer and worlds.
        ndk { abiFilters += "arm64-v8a" }
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            ndk { abiFilters += "x86_64" }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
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

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    // Workstream A
    implementation(project(":core-xr"))
    implementation(project(":core-ui"))
    implementation(project(":feature-workspace"))
    // Workstream B
    implementation(project(":feature-openai"))
    implementation(project(":feature-voice"))
    implementation(project(":native-neutts"))
    // Workstream C
    implementation(project(":native-bloodxr"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Jetpack XR: Compose for XR UI, SceneCore entities, runtime Session, ARCore hand tracking.
    implementation(libs.xr.runtime)
    implementation(libs.xr.manifest)
    implementation(libs.xr.scenecore)
    implementation(libs.xr.arcore)
    implementation(libs.xr.compose)
    // Required for R8-ready Android XR builds; compileOnly is mandated by Google.
    compileOnly("com.android.extensions.xr:extensions-xr:1.5.0")

    testImplementation(libs.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.test.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
