// Plugin versions are declared once here so every module shares one classloader.
buildscript {
    val coreOnly = (project.findProperty("coreOnly") as String?) == "true"
    val designPreview = (project.findProperty("designPreview") as String?) == "true"
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.2.20")
        classpath("org.jetbrains.kotlin:kotlin-serialization:2.2.20")
        if (designPreview) {
            classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.2.20")
        } else if (!coreOnly) {
            classpath("com.android.tools.build:gradle:8.13.0")
            classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.2.20")
            classpath("com.google.devtools.ksp:symbol-processing-gradle-plugin:2.2.20-2.0.4")
        }
    }
}
