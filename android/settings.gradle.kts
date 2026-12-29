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
        // A library module cannot bundle a direct files("*.aar") dependency.
        // Resolve the optional Prefab runtime only from the developer's local file.
        exclusiveContent {
            forRepository {
                ivy {
                    name = "localNeuTts"
                    url = uri("native-neutts/libs")
                    patternLayout { artifact("[artifact].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("com.neuphonic", "neutts") }
        }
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
