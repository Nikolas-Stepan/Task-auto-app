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

rootProject.name = "Spillway"

// `:core` is pure Kotlin/JVM (domain logic, scheduling, extraction, policy, agent jobs)
// and builds anywhere Maven Central is reachable.
include(":core")

// `:app` needs the Android Gradle Plugin + AndroidX from Google's Maven repository.
// Pass -PcoreOnly=true to build/test only the JVM core (e.g. on CI without the Android SDK).
if (providers.gradleProperty("coreOnly").orNull != "true") {
    include(":app")
}
