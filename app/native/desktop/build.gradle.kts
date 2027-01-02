plugins {
    kotlin("jvm") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
    id("org.jetbrains.compose") version "1.13.0"
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
}

compose.desktop {
    application {
        mainClass = "audiostems.desktop.MainKt"
        // the audio core's library (app/native/audio, built by CMake) goes in resources/<os>-<arch>/ (not in git)
        nativeDistributions {
            packageName = "Einspila"
            packageVersion = "34.0.0"
            appResourcesRootDir.set(layout.projectDirectory.dir("resources"))
        }
    }
}
