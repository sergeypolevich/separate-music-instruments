// The Android app's own logic (engine, api, youtube: the same files, not copies) as a framework for the iOS app.
// What those files take from Java is in src/iosMain (java.*, org.json, ai.onnxruntime, kotlin.*), written for iOS.
// Compiles on Windows too (compileKotlinIosArm64); linking and the tests need a Mac. Run with ../android/gradlew -p .
plugins { kotlin("multiplatform") version "2.2.20" }

val youtube = findProperty("youtube") != "false" // as the Android app: a build for the store leaves YouTube out

// The shared tests, their names without the commas Kotlin/Native does not take.
val sharedTests = tasks.register<Sync>("sharedTests") {
    for (module in listOfNotNull("engine", "api", "youtube".takeIf { youtube })) from("../android/$module/src/test/kotlin") { into(module) }
    into(layout.buildDirectory.dir("sharedTests"))
    filteringCharset = "UTF-8"
    filter { line: String -> if (line.startsWith("    fun `")) line.substringBeforeLast('`').replace(",", "") + "`" + line.substringAfterLast('`') else line }
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }
    compilerOptions {
        freeCompilerArgs.add("-Xallow-kotlin-package") // src/iosMain/kotlin/kotlin: the names Kotlin/JVM sees unimported
        optIn.addAll("kotlin.experimental.ExperimentalObjCRefinement", "kotlin.time.ExperimentalTime", "kotlinx.cinterop.ExperimentalForeignApi", "kotlinx.cinterop.BetaInteropApi",
            "kotlin.experimental.ExperimentalNativeApi", "kotlin.native.runtime.NativeRuntimeApi", "kotlin.concurrent.atomics.ExperimentalAtomicApi")
    }
    sourceSets {
        iosMain {
            kotlin.srcDirs("../android/engine/src/main/kotlin", "../android/api/src/main/kotlin")
            kotlin.srcDir("../android/app/src/${if (youtube) "youtube" else "noyoutube"}/kotlin") // Sources.kt
            if (youtube) kotlin.srcDir("../android/youtube/src/main/kotlin")
        }
        iosTest {
            kotlin.srcDir(sharedTests)
            dependencies { implementation(kotlin("test")) }
        }
    }
}

// The tests run in a simulator on a Mac, which reads the computer's files; simctl passes on SIMCTL_CHILD_ variables.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_web", file("../web").path)
    environment("SIMCTL_CHILD_i18nPy", file("../audio_stems/i18n.py").path)
    environment("SIMCTL_CHILD_testResources", file("../android/engine/src/test/resources").path)
    System.getenv("AUDIO_STEMS_LIVE_YOUTUBE")?.let { environment("SIMCTL_CHILD_AUDIO_STEMS_LIVE_YOUTUBE", it) }
    testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
