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

val coreOnly = providers.gradleProperty("coreOnly").orNull == "true"
val designPreview = providers.gradleProperty("designPreview").orNull == "true"

if (designPreview) {
    // Renders the Relay design system on the desktop JVM (JetBrains Compose from Maven Central) so the
    // components can be inspected and contrast-checked without the Android SDK: -PdesignPreview=true.
    include(":design-preview")
} else if (!coreOnly) {
    // `:design` (the Relay design system) and `:app` need the Android Gradle Plugin + AndroidX from
    // Google's Maven repository. Pass -PcoreOnly=true to build/test only the JVM core.
    include(":design")
    include(":app")
}
