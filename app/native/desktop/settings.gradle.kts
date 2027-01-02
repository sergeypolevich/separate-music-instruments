// The desktop app (docs/NATIVE.md). A build of its own for now; version 36 joins it with the phones' Kotlin core.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "einspila-desktop"
