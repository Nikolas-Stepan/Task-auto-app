plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    api("com.squareup.okhttp3:okhttp:4.12.0")
    // Official Anthropic SDK (Kotlin/Java) for the Claude adapter.
    implementation("com.anthropic:anthropic-java:3.18.0")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}

tasks.register<JavaExec>("trainDecisionModel") {
    group = "spillway"
    description = "Retrains the bundled decision classifier and writes its weights to src/main/resources."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.spillway.core.decision.DecisionTrainer")
    args = listOf(project.file("src/main/resources/decision/decision-model-v1.json").path)
}

// Native bridge tests (host-built JNI libraries + tiny test models); skipped when not configured.
tasks.withType<Test>().configureEach {
    listOf("nativeDir" to "spillway.native.dir", "testGguf" to "spillway.test.gguf",
        "testWhisper" to "spillway.test.whisper", "testWav" to "spillway.test.wav").forEach { (prop, sys) ->
        project.findProperty("spillway.$prop")?.let { systemProperty(sys, it.toString()) }
    }
    // Re-run when the host-built libraries change.
    project.findProperty("spillway.nativeDir")?.let { dir -> inputs.files(fileTree(dir.toString()) { include("*.so") }).optional() }
}
