// The separation engine in plain Kotlin: no Android classes, so it is tested on the desktop JVM.
plugins {
    kotlin("jvm")
}

// Built with Android Studio's JDK, as bytecode Android runs.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}

val onnxRuntime = "1.32.0"

dependencies {
    // The Android app brings onnxruntime-android: the same ai.onnxruntime API.
    compileOnly("com.microsoft.onnxruntime:onnxruntime:$onnxRuntime")
    compileOnly("org.json:json:20250517") // Android has org.json built in; the desktop tests bring their own
    testImplementation("org.json:json:20250517")
    // shortcut: an older desktop build, as 1.20+ crash in the old msvcp140.dll that Android Studio's JDK loads;
    // move to $onnxRuntime when that JDK ships a newer one.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.18.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // The model test runs when the exported model is there (tools/android_models/export_htdemucs.py --out <dir>).
    System.getenv("AUDIO_STEMS_ANDROID_MODELS")?.let { environment("AUDIO_STEMS_ANDROID_MODELS", it) }
    maxHeapSize = "3g"
    testLogging { showStandardStreams = true }
}
