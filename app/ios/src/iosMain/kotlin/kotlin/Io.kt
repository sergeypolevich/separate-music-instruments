package kotlin.io

fun ByteArray.inputStream(): java.io.InputStream = java.io.ByteArrayInputStream(this)
