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
    }
}

rootProject.name = "PhotoSort"
include(":core")    // Pure Kotlin logic, tested on any computer
//APP include(":app")     // PhotoSort: sees photos, has no internet permission
//APP include(":updater") // PhotoSort Updater: has internet, cannot see photos

// Raise vulnerable build tooling libraries to patched versions.
apply(from = "gradle/security-floors.settings.gradle.kts")
