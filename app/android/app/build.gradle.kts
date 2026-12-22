import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
}

val youtube = findProperty("youtube") != "false"
// Release signing: android/keystore.properties (ignored by git) names storeFile, storePassword, keyAlias, keyPassword.
val keystore = rootProject.file("keystore.properties").takeIf { it.isFile }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

android {
    namespace = "audiostems.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sergeypolevich.audiostems"
        minSdk = 29
        targetSdk = 36
        // The app's whole version number (app/VERSION) is both: reports carry it, and Play needs it to grow
        versionCode = rootProject.file("../VERSION").readText().trim().toInt()
        versionName = versionCode.toString()
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") } // phones and the emulator; 32-bit ones lack the memory
        // The htdemucs weights from their author's Hugging Face repository at a pinned revision, fetched on the first
        // separation (not redistributed: their license is unclear); `-PmodelUrl=http://127.0.0.1:<port>/...` with adb
        // reverse tries the download from the computer (debug builds allow plain http to 127.0.0.1 only).
        val modelUrl = (findProperty("modelUrl") as String?)
            ?: "https://huggingface.co/adefossez/HTDemucs/resolve/cbc8a9b1a87023b7fd74e7b3412e6321c0eab003/955717e8.safetensors"
        buildConfigField("String", "MODEL_URL", "\"$modelUrl\"")
    }

    // The desktop's page as it is: app/web is the app's assets, nothing is copied.
    sourceSets["main"].assets.srcDir("../../web")
    // YouTube songs and links, for testing on the phone; -Pyoutube=false leaves them out (the store build)
    sourceSets["main"].java.srcDir(if (youtube) "src/youtube/kotlin" else "src/noyoutube/kotlin")

    buildFeatures { buildConfig = true }

    if (keystore != null) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(keystore.getProperty("storeFile"))
            storePassword = keystore.getProperty("storePassword")
            keyAlias = keystore.getProperty("keyAlias")
            keyPassword = keystore.getProperty("keyPassword")
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}

dependencies {
    implementation(project(":engine"))
    implementation(project(":api"))
    if (youtube) implementation(project(":youtube"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
}
