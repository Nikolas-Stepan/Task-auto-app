import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Desktop-JVM harness for the Relay design system. Compiles the same sources as :design (minus the
// Android font binding) against JetBrains Compose, renders a component gallery to PNG and runs
// contrast checks on the colour tokens.
//   ./gradlew -PdesignPreview=true :design-preview:test :design-preview:render
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
}


kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    sourceSets.getByName("main").kotlin.srcDir("../design/src/main/kotlin")
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// 1.8.x: the last JetBrains Compose line whose desktop artifacts resolve from Maven Central alone
// (1.9 depends on AndroidX multiplatform artifacts hosted only on Google Maven). The shared sources
// therefore stick to APIs available in Compose 1.8.
val compose = "1.8.2"
val skiko = "0.9.4.2"
// Normally the AndroidX pieces JetBrains Compose depends on (collection, lifecycle, annotation) come from
// Google Maven like everything else. For networks where only Maven Central is reachable, pass
// -Prelay.collectionJar=/path/androidx-collection.jar (built from the AndroidX sources; see
// docs/DESIGN.md): lifecycle and annotation are then left out – the offscreen ImageComposeScene used for
// rendering never touches lifecycle, and the annotations are compile-time only.
val localCollection = (findProperty("relay.collectionJar") as String?)?.let(::file)
if (localCollection != null) {
    configurations.all {
        exclude(group = "androidx.lifecycle")
        exclude(group = "androidx.annotation")
        exclude(group = "androidx.arch.core")
        exclude(group = "androidx.collection")
    }
}

dependencies {
    implementation("org.jetbrains.compose.ui:ui-desktop:$compose")
    implementation("org.jetbrains.compose.foundation:foundation-desktop:$compose")
    implementation("org.jetbrains.compose.material3:material3-desktop:$compose")
    implementation("org.jetbrains.skiko:skiko-awt-runtime-linux-x64:$skiko")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    if (localCollection != null) implementation(files(localCollection))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
}

tasks.test { useJUnitPlatform() }

tasks.register<JavaExec>("render") {
    group = "verification"
    description = "Renders the Relay gallery (light + dark) to build/gallery/*.png"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.spillway.design.preview.RenderKt")
    args(layout.buildDirectory.dir("gallery").get().asFile.absolutePath, rootProject.file("design/src/main/res/font").absolutePath)
    systemProperty("java.awt.headless", "true")
}
