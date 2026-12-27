import org.gradle.api.initialization.resolve.RepositoriesMode

pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "blood-aura"

// Workstream A (shared protocol, spatial workspace, app shell)
include(":core-xr")
include(":core-ui")
include(":feature-workspace")
include(":app")

// Workstream B (voice + local NeuTTS Mini 1)
include(":feature-openai")
include(":feature-voice")
include(":native-neutts")

// Workstream C (Blood XR native spatial container)
include(":native-bloodxr")
