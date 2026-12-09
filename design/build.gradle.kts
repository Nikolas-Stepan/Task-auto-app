import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Relay: Spillway's design system. Tokens and components only – no app logic, no dependency on :core.
// Everything under src/main/kotlin is plain Compose (no android.* imports) so the same sources also
// compile in :design-preview on the desktop JVM. Android-only bindings (bundled fonts) live in src/android.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.spillway.design"
    compileSdk = 36
    defaultConfig { minSdk = 31 }
    sourceSets.getByName("main").java.srcDirs("src/main/kotlin", "src/android/kotlin")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.09.00")
    api(composeBom)
    api("androidx.compose.ui:ui")
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
