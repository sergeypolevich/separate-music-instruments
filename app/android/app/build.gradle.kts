plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "audiostems.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sergeypolevich.audiostems"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") } // phones and the emulator; 32-bit ones lack the memory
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
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
}
