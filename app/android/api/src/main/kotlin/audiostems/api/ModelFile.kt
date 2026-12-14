package audiostems.api

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * The separation model in [file], fetched once from [url] when absent, as the desktop's verify_weights: it is used
 * only when its SHA-256 is [sha256]. The download goes to `<file>.part` and is renamed only after the check, so an
 * interrupted or wrong one is never taken for the model. [progress] hears the share downloaded, from 0 to 1.
 */
class ModelFile(
    val file: File,
    private val url: String,
    private val sha256: String,
    private val size: Long,
    private val open: (String) -> InputStream = { URL(it).openStream() },
) {
    class Corrupt : IOException("the downloaded model does not match its SHA-256")
    class NoSpace : IOException("not enough space for the model")

    @Volatile var progress: ((Double) -> Unit)? = null
    @Volatile private var checked = false // hashing 174 MB takes a moment: once per process

    @Synchronized
    fun ensure(): File {
        if (checked && file.isFile) return file
        if (file.isFile && hash(file.inputStream()) == sha256) return file.also { checked = true }
        if (file.absoluteFile.parentFile.usableSpace < size) throw NoSpace()
        val partial = File(file.path + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            DigestInputStream(open(url), digest).use { input ->
                partial.outputStream().buffered(1 shl 20).use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var done = 0L
                    var reported = -1
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        done += count
                        val percent = (done * 100 / size).toInt()
                        if (percent != reported) { reported = percent; progress?.invoke(minOf(1.0, done.toDouble() / size)) }
                    }
                }
            }
            if (hex(digest.digest()) != sha256) throw Corrupt()
            file.delete()
            if (!partial.renameTo(file)) throw IOException("could not rename $partial")
        } finally {
            partial.delete()
        }
        checked = true
        return file
    }

    private fun hash(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(input, digest).use { stream -> val buffer = ByteArray(1 shl 16); while (stream.read(buffer) >= 0) Unit }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
