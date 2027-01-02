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
    // iPhone and iPad: the same UI (src/ui) and core; the audio core through cinterop, linked by the Xcode app (../ios)
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.compilations.getByName("main") {
            cinterops.create("einspila_audio") { definitionFile = file("../audio/einspila_audio.def"); includeDirs("../audio/include") }
            compileTaskProvider.configure {
                compilerOptions {
                    freeCompilerArgs.add("-Xallow-kotlin-package") // ../../ios/src/iosMain/kotlin/kotlin: what Kotlin/JVM has unimported
                    optIn.addAll("kotlin.experimental.ExperimentalObjCRefinement", "kotlin.time.ExperimentalTime", "kotlinx.cinterop.ExperimentalForeignApi",
                        "kotlinx.cinterop.BetaInteropApi", "kotlin.experimental.ExperimentalNativeApi", "kotlin.native.runtime.NativeRuntimeApi",
                        "kotlin.concurrent.atomics.ExperimentalAtomicApi")
                }
            }
        }
        target.binaries.framework { baseName = "EinspilaKit"; isStatic = true }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
        }
        // the desktop and Android reach the audio core the same way, through JNI
        // the UI and the core for every platform: not a shared source set, as they use java.* (iOS: ../../ios's stand-ins)
        val shared = listOfNotNull("src/ui/kotlin", "$core/engine/src/main/kotlin", "$core/api/src/main/kotlin",
            "$core/app/src/${if (youtube) "youtube" else "noyoutube"}/kotlin", // Sources.kt
            "$core/youtube/src/main/kotlin".takeIf { youtube })
        val jniMain by creating {
            dependsOn(commonMain.get())
            kotlin.srcDirs(shared)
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
        iosMain {
            kotlin.srcDirs(shared)
            kotlin.srcDirs(listOf("java", "org", "ai", "kotlin").map { "../../ios/src/iosMain/kotlin/$it" })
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
