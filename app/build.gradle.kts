import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val buildNative = (findProperty("spillway.native") as String?) != "false"
// The public binary also runs on older ARM64 processors without dotprod or FP16.
val armArch = (findProperty("spillway.armArch") as String?) ?: "armv8-a"
val keyPath = providers.environmentVariable("SPILLWAY_KEYSTORE").orNull

android {
    namespace = "app.spillway"
    // Translation tables, shared with the iPhone app: /shared/i18n/<language>.json → assets/i18n/.
    sourceSets.getByName("main").assets.srcDir("../shared")
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "app.spillway"
        minSdk = 31
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
        ndk {
            // Add x86_64 with -Pspillway.emulator=true for emulators.
            abiFilters += listOf("arm64-v8a")
            if (findProperty("spillway.emulator") == "true") abiFilters += "x86_64"
        }
        if (buildNative) {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DSPILLWAY_ARM_ARCH=$armArch", "-DANDROID_STL=c++_static")
                    // Local checkouts avoid re-downloading upstream sources: -Pspillway.llamaDir=… -Pspillway.whisperDir=…
                    (findProperty("spillway.llamaDir") as String?)?.let { arguments += "-DSPILLWAY_LLAMA_DIR=$it" }
                    (findProperty("spillway.whisperDir") as String?)?.let { arguments += "-DSPILLWAY_WHISPER_DIR=$it" }
                }
            }
        }
        buildConfigField("boolean", "NATIVE_BUILT", buildNative.toString())
    }

    if (buildNative) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
                // A short staging path helps Ninja on Windows when the checkout is deeply nested.
                (findProperty("spillway.cxxDir") as String?)?.let { buildStagingDirectory = file(it) }
            }
        }
    }

    signingConfigs {
        if (keyPath != null) {
            create("distribution") {
                storeFile = file(keyPath)
                storePassword = providers.environmentVariable("SPILLWAY_STORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("SPILLWAY_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("SPILLWAY_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // Contributors can build unsigned releases. Never silently distribute a debug certificate.
            signingConfig = signingConfigs.findByName("distribution")
            ndk.debugSymbolLevel = "SYMBOL_TABLE"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/INDEX.LIST",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/*.kotlin_module",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
        optIn.add("androidx.compose.foundation.layout.ExperimentalLayoutApi")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core"))
    implementation(project(":design"))

    val composeBom = platform("androidx.compose:compose-bom:2025.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-process:2.9.2")
    implementation("androidx.navigation:navigation-compose:2.9.0")

    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")

    implementation("androidx.work:work-runtime-ktx:2.10.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Reads text in shared screenshots on the phone (model bundled in the APK; no download, no image upload).
    implementation("com.google.mlkit:text-recognition:16.0.1")

    testImplementation("junit:junit:4.13.2")
}
