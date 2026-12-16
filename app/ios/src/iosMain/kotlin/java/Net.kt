package java.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import platform.Foundation.NSCondition
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.create
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.posix.memcpy

object URLDecoder {
    fun decode(text: String, @Suppress("UNUSED_PARAMETER") charset: String): String {
        val out = ByteArrayOutputStream()
        var at = 0
        while (at < text.length) {
            if (text[at] == '%') {
                val byte = text.substring(at + 1, minOf(at + 3, text.length)).takeIf { it.length == 2 }?.toIntOrNull(16)
                    ?: throw IllegalArgumentException("a wrong % in \"$text\"")
                out.write(byteArrayOf(byte.toByte()))
                at += 3
            } else {
                val next = text.indexOf('%', at).let { if (it < 0) text.length else it }
                out.write(text.substring(at, next).replace('+', ' ').encodeToByteArray())
                at = next
            }
        }
        return out.toString()
    }
}

object URLEncoder {
    fun encode(text: String, @Suppress("UNUSED_PARAMETER") charset: String): String = buildString {
        for (byte in text.encodeToByteArray()) {
            val c = (byte.toInt() and 0xff).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in ".-*_") append(c) else if (c == ' ') append('+')
            else append('%').append(c.code.toString(16).uppercase().padStart(2, '0'))
        }
    }
}

class URISyntaxException(message: String) : Exception(message)

/** RFC 3986's parts of a link, undecoded but for [path]; a text with a character no link may hold is refused. */
class URI(text: String) {
    val scheme: String?
    val rawUserInfo: String?
    val host: String?
    val port: Int
    val path: String?
    val rawQuery: String?

    init {
        if (text.any { it <= ' ' || it in "\"<>\\^`{|}" } || BAD_ESCAPE.containsMatchIn(text)) throw URISyntaxException("Illegal character in $text")
        val parts = PARTS.matchEntire(text) ?: throw URISyntaxException(text)
        fun part(i: Int) = parts.groups[i]?.value
        scheme = part(1)
        val authority = part(2)?.let { AUTHORITY.matchEntire(it) }
        rawUserInfo = authority?.groups?.get(1)?.value
        host = authority?.groups?.get(2)?.value?.ifEmpty { null }
        port = authority?.groups?.get(3)?.value?.toIntOrNull() ?: -1
        path = part(3)?.let { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }
        rawQuery = part(4)
    }

    private companion object {
        val PARTS = Regex("(?:([A-Za-z][A-Za-z0-9+.-]*):)?(?://([^/?#]*))?([^?#]*)(?:\\?([^#]*))?(?:#.*)?")
        val AUTHORITY = Regex("(?:([^@]*)@)?(\\[[^\\]]*\\]|[^:]*)(?::(\\d*))?")
        val BAD_ESCAPE = Regex("%(?![0-9A-Fa-f]{2})")
    }
}

@kotlin.native.HiddenFromObjC // Swift has its own URL
class URL(private val text: String) {
    private val parts = URI(text)
    val host: String get() = parts.host ?: ""
    val path: String get() = parts.path ?: ""
    val query: String? get() = parts.rawQuery
    fun openConnection(): HttpURLConnection = HttpURLConnection(this)
    fun openStream(): InputStream = openConnection().run {
        if (responseCode !in 200..299) { inputStream.close(); throw IOException("$host answered $responseCode") }
        inputStream
    }
    override fun toString() = text
}

/** One request through NSURLSession, its answer read as it comes. */
open class HttpURLConnection(protected val url: URL) {
    var requestMethod = "GET"
    var connectTimeout = 0
    var readTimeout = 60_000 // NSURLSession counts the time without data
    var doOutput = false
    private val headers = mutableMapOf<String, String>()
    private val body = ByteArrayOutputStream()
    private val answer by lazy { Download(request()) }

    fun setRequestProperty(name: String, value: String) { headers[name] = value }
    // Java's getters, which the tests override, and Kotlin's names for them
    open fun getOutputStream(): OutputStream = body
    open fun getResponseCode(): Int = answer.status()
    open fun getInputStream(): InputStream = answer
    open fun connect() {}
    open fun usingProxy() = false
    open fun disconnect() = answer.close()
    val outputStream: OutputStream get() = getOutputStream()
    val responseCode: Int get() = getResponseCode()
    val inputStream: InputStream get() = getInputStream()

    private fun request(): NSMutableURLRequest {
        val address = NSURL.URLWithString(url.toString()) ?: throw IOException("a malformed address")
        return NSMutableURLRequest(address).also { request ->
            request.setHTTPMethod(requestMethod)
            request.setTimeoutInterval(maxOf(readTimeout, connectTimeout, 1000) / 1000.0)
            for ((name, value) in headers) request.setValue(value, forHTTPHeaderField = name)
            if (doOutput) request.setHTTPBody(body.toByteArray().toNSData())
        }
    }
}

fun ByteArray.toNSData(): NSData = memScoped { NSData.create(bytes = allocArrayOf(this@toNSData), length = size.toULong()) }

/** The answer's bytes in the order they come; the network waits while [LIMIT] of them are unread. */
private class Download(request: NSMutableURLRequest) : InputStream() {
    private val changed = NSCondition()
    private val chunks = ArrayDeque<ByteArray>()
    private var waiting = 0
    private var at = 0
    private var code = 0
    private var ended = false
    private var failure: String? = null
    private val session = NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.ephemeralSessionConfiguration, Receiver(this),
        NSOperationQueue().apply { maxConcurrentOperationCount = 1 })

    init { session.dataTaskWithRequest(request).resume() }

    private inline fun <T> locked(work: () -> T): T {
        changed.lock()
        try { return work() } finally { changed.unlock() }
    }

    fun status(): Int = locked {
        while (code == 0 && !ended) changed.wait()
        if (code == 0) throw IOException(failure ?: "no answer")
        code
    }

    override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

    override fun read(b: ByteArray, off: Int, len: Int): Int = locked {
        while (chunks.isEmpty() && !ended) changed.wait()
        val chunk = chunks.firstOrNull() ?: if (failure != null) throw IOException(failure) else return -1
        val count = minOf(len, chunk.size - at)
        chunk.copyInto(b, off, at, at + count)
        at += count
        if (at == chunk.size) { chunks.removeFirst(); at = 0; waiting -= chunk.size; changed.broadcast() }
        count
    }

    override fun close() {
        locked { if (!ended) { ended = true; failure = "closed" }; chunks.clear(); changed.broadcast() }
        session.invalidateAndCancel()
    }

    fun answered(status: Int) = locked { code = status; changed.broadcast() }
    fun arrived(bytes: ByteArray) = locked {
        while (waiting > LIMIT && !ended) changed.wait()
        if (!ended && bytes.isNotEmpty()) { chunks.addLast(bytes); waiting += bytes.size; changed.broadcast() }
    }
    fun finished(error: String?) {
        locked { if (!ended) { ended = true; failure = error }; changed.broadcast() }
        session.finishTasksAndInvalidate() // the session keeps its delegate until then
    }

    private class Receiver(private val to: Download) : NSObject(), NSURLSessionDataDelegateProtocol {
        override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveResponse: NSURLResponse,
                                completionHandler: (NSURLSessionResponseDisposition) -> Unit) {
            to.answered((didReceiveResponse as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 200)
            completionHandler(NSURLSessionResponseAllow)
        }

        override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) = autoreleasepool {
            val bytes = ByteArray(didReceiveData.length.toInt())
            if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), didReceiveData.bytes, didReceiveData.length) }
            to.arrived(bytes)
        }

        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) =
            to.finished(didCompleteWithError?.localizedDescription)
    }

    private companion object { const val LIMIT = 8 * 1024 * 1024 }
}
