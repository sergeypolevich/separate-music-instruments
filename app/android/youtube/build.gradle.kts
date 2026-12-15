// YouTube search and audio download for the phone, in plain Kotlin (tested on the desktop JVM). A separate module so
// a build for the store leaves it out: ./gradlew -Pyoutube=false (Google Play does not accept YouTube downloaders).
plugins {
    kotlin("jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}

dependencies {
    compileOnly("org.json:json:20250517") // Android has org.json built in; the desktop tests bring their own
    testImplementation("org.json:json:20250517")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // opt-in, against the real YouTube: AUDIO_STEMS_LIVE_YOUTUBE=1
    environment("AUDIO_STEMS_LIVE_YOUTUBE", System.getenv("AUDIO_STEMS_LIVE_YOUTUBE") ?: "")
}
