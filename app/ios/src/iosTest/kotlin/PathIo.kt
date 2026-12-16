package kotlin.io.path

fun createTempDirectory(prefix: String) = java.nio.file.Files.createTempDirectory(prefix)
