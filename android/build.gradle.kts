// Blood Aura — Android XR root build script.
// All Android modules (including the voice / Blood XR workstreams) resolve their
// plugin versions from the :app / :core-xr version catalog declared here.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

tasks.register<Delete>("clean") {
    delete(layout.buildDirectory)
}
