import java.time.Duration

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
    id("org.jetbrains.compose") version "1.9.3"
    id("com.android.application") version "8.13.1"
}

val youtube = findProperty("youtube") != "false" // as the phones: a build for the store leaves YouTube out
val core = "../../android" // the phones' Kotlin core, the same files (docs/NATIVE.md, version 36)

kotlin {
    jvm("desktop")
    androidTarget { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
        }
        // the desktop and Android reach the audio core the same way, through JNI
        val jniMain by creating {
            dependsOn(commonMain.get())
            kotlin.srcDirs("$core/engine/src/main/kotlin", "$core/api/src/main/kotlin")
            kotlin.srcDir("$core/app/src/${if (youtube) "youtube" else "noyoutube"}/kotlin") // Sources.kt
            if (youtube) kotlin.srcDir("$core/youtube/src/main/kotlin")
        }
        named("desktopMain") {
            dependsOn(jniMain)
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
                implementation("org.json:json:20250517") // Android has it built in
            }
        }
        named("desktopTest").dependencies {
            implementation(compose.desktop.uiTestJUnit4)
            implementation(compose.desktop.currentOs)
            implementation(kotlin("test"))
        }
        androidMain {
            dependsOn(jniMain)
            dependencies {
                implementation("androidx.activity:activity-compose:1.10.1")
                implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
            }
        }
    }
}

android {
    namespace = "audiostems.android"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "com.einspila.preview"  // next to the current app, not over it
        minSdk = 29
        targetSdk = 36
        versionCode = 35
        versionName = "35"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    externalNativeBuild { cmake { path = file("../audio/CMakeLists.txt") } }
    // measured as users get it: not debuggable (ART compiles it; Compose's debug helpers off); signed with the debug key
    // shortcut: a preview only; the finished app signs with com.einspila.app's key
    buildTypes { release { signingConfig = signingConfigs.getByName("debug") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// the UI tests play through the audio core built into resources/<os>-<arch>/ (not in git)
tasks.named<Test>("desktopTest") {
    timeout.set(Duration.ofMinutes(2))  // about 4x a normal run (30 s of tests): a hang stops, not waits
    systemProperty("java.library.path", file("resources").listFiles().orEmpty().joinToString(File.pathSeparator))
}

compose.desktop {
    application {
        mainClass = "audiostems.desktop.MainKt"
        // the audio core's library (app/native/audio, built by CMake) goes in resources/<os>-<arch>/ (not in git)
        nativeDistributions {
            packageName = "Einspila"
            packageVersion = "35.0.0"
            appResourcesRootDir.set(layout.projectDirectory.dir("resources"))
        }
    }
}
