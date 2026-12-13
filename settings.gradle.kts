pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Only the Polar BLE SDK is resolved from JitPack.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.polarofficial") }
        }
    }
}

rootProject.name = "athlete"
include(":app")
include(":core:plan")
include(":core:recording")
include(":core:hrv")
include(":core:backup")
include(":core:strength")
include(":core:training")
include(":tools:inspect")
