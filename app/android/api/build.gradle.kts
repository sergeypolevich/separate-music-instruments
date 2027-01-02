import java.time.Duration

// The local API the page talks to, in plain Kotlin: no Android classes, so it is tested on the desktop JVM.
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
    implementation(project(":engine"))
    compileOnly("org.json:json:20250517") // Android has org.json built in; the desktop tests bring their own
    testImplementation("org.json:json:20250517")
    testImplementation(kotlin("test"))
}

tasks.test {
    timeout.set(Duration.ofMinutes(3))  // about 4x a normal run: a hang stops, not waits
    useJUnitPlatform()
    systemProperty("junit.jupiter.execution.timeout.default", "60 s")  // one test: the slowest takes a few seconds
    systemProperty("web", rootDir.resolve("../web").absolutePath)
    systemProperty("i18nPy", rootDir.resolve("../audio_stems/i18n.py").absolutePath)
}
