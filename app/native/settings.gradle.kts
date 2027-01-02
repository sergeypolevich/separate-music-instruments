// The native apps (docs/NATIVE.md): one Kotlin Multiplatform module for the desktop and Android (iOS next).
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

rootProject.name = "einspila-native"
include(":app")
