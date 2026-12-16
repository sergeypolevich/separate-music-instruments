package audiostems.youtube

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder

/** A link or text the app does not take (the page shows the message; the desktop's texts). */
class Unsupported(message: String) : Exception(message)

/** What the user typed, as the desktop's YouTubeSourceAdapter reads it: kind "search_query" or "video_url". */
class Source(val kind: String, val value: String)

class Video(val id: String, val title: String)

/** The video offers no audio-only stream. */
class NoAudio : IOException("No audio stream offered")

/**
 * The desktop's YouTube adapter (youtube.py, pytubefix) for the phone, through YouTube's own InnerTube API: a search
 * takes the first result; the audio is the audio-only webm (or [preferred]: an iPhone opens no webm) of the highest
 * bitrate, else another audio-only stream,
 * fetched in 10 MB parts (YouTube slows whole-file requests). Only public videos; nothing is deciphered or bypassed:
 * a video whose streams are not plainly offered fails with «Audio download failed».
 */
class YouTube(private val preferred: String = "audio/webm", private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }) {

    fun search(query: String): List<Video> {
        val answer = post("search", JSONObject().put("context", context(WEB)).put("query", query), WEB)
        val found = mutableListOf<Video>()
        fun walk(value: Any?) {
            when (value) {
                is JSONObject -> value.optJSONObject("videoRenderer")?.let { video ->
                    val title = video.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    if (video.has("videoId") && title != null) found += Video(video.getString("videoId"), title)
                } ?: value.keys().forEach { walk(value.get(it)) }
                is JSONArray -> for (i in 0 until value.length()) walk(value.get(i))
            }
        }
        walk(answer)
        return found
    }

    /** The video's audio into [folder] as source.<webm|m4a> (through a .part file); returns its title and file. */
    fun download(id: String, folder: File, progress: (Double) -> Unit = {}): Pair<String, File> {
        // the desktop's clients (pytubefix's VISION_OS, then IOS): neither needs YouTube's player script, so no
        // stream signature is ever deciphered
        // as pytubefix: the WEB client's visitorData goes with the request, else YouTube asks to sign in
        val visitor = post("player", JSONObject().put("context", context(WEB)).put("videoId", id), WEB)
            .optJSONObject("responseContext")?.optString("visitorData")
        var refused = ""
        val (player, client) = PLAYERS.firstNotNullOfOrNull { client ->
            val context = context(client).apply { if (!visitor.isNullOrEmpty()) getJSONObject("client").put("visitorData", visitor) }
            val answer = post("player", JSONObject().put("context", context).put("videoId", id).put("contentCheckOk", true), client)
            val status = answer.optJSONObject("playabilityStatus")?.optString("status")
            if (status == "OK") answer to client else null.also { refused += "${client.name}: $status " }
        } ?: throw IOException("Video is not playable: $refused")
        val title = player.getJSONObject("videoDetails").getString("title")
        val formats = player.getJSONObject("streamingData").getJSONArray("adaptiveFormats")
        val audio = (0 until formats.length()).map(formats::getJSONObject)
            .filter { it.optString("mimeType").startsWith("audio/") && it.has("url") && !it.optBoolean("isDrc") }
        val chosen = audio.filter { it.getString("mimeType").startsWith(preferred) }.maxByOrNull { it.optLong("bitrate") }
            ?: audio.maxByOrNull { it.optLong("bitrate") } ?: throw NoAudio()
        val extension = if (chosen.getString("mimeType").startsWith("audio/webm")) "webm" else "m4a"
        val size = chosen.optString("contentLength").toLongOrNull() ?: throw IOException("Stream size unknown")
        val target = File(folder, "source.$extension")
        val part = File(folder, "source.$extension.part")
        try { part.outputStream().use { out ->
            var at = 0L
            while (at < size) {
                val end = minOf(size, at + PART) - 1
                val connection = open(URL("${chosen.getString("url")}&range=$at-$end"))
                connection.setRequestProperty("User-Agent", client.agent)
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                if (connection.responseCode !in 200..299) throw IOException("Audio stream answered ${connection.responseCode}")
                at += connection.inputStream.use { it.copyTo(out) }
                progress(at.toDouble() / size)
            }
        } } catch (e: Throwable) { part.delete(); throw e } // a cancel too
        if (part.length() != size || !part.renameTo(target)) { part.delete(); throw IOException("Audio stream incomplete") }
        return title to target
    }

    private fun post(endpoint: String, body: JSONObject, client: Client): JSONObject {
        val connection = open(URL("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false"))
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("User-Agent", client.agent)
        connection.setRequestProperty("X-YouTube-Client-Name", client.number)
        connection.setRequestProperty("X-YouTube-Client-Version", client.version)
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        if (connection.responseCode !in 200..299) throw IOException("YouTube answered ${connection.responseCode}")
        return JSONObject(connection.inputStream.use(InputStream::readBytes).toString(Charsets.UTF_8))
    }

    private class Client(val name: String, val number: String, val version: String, val agent: String, val extra: Map<String, Any> = emptyMap())

    private fun context(client: Client) = JSONObject().put("client", JSONObject(client.extra)
        .put("clientName", client.name).put("clientVersion", client.version).put("hl", "en"))

    companion object {
        private const val PART = 10L * 1024 * 1024
        // shortcut: InnerTube clients change their versions; when YouTube refuses one, update it (as pytubefix and yt-dlp do)
        private val WEB = Client("WEB", "1", "2.20250312.04.00", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0 Safari/537.36")
        private val PLAYERS = listOf( // pytubefix 11.2's VISION_OS and IOS
            Client("VISIONOS", "101", "1.02", "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
                mapOf("deviceMake" to "Apple", "platform" to "MOBILE", "osName" to "visionOS", "osVersion" to "26.5.23O471", "deviceModel" to "RealityDevice17,1")),
            Client("IOS", "5", "21.26.4", "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
                mapOf("deviceMake" to "Apple", "platform" to "MOBILE", "osName" to "iPhone", "osVersion" to "18.1.0.22B83", "deviceModel" to "iPhone16,2")))

        private val HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be")

        /** As the desktop's YouTubeSourceAdapter.normalize: text is a search, a link must be an https YouTube video. */
        fun normalize(input: String): Source {
            val candidate = input.trim()
            if (candidate.isEmpty()) throw Unsupported("Input cannot be empty")
            val first = candidate.substringBefore('/').substringBefore('?').lowercase().trimEnd('.')
            val parsed = runCatching { URI(candidate) }.getOrNull()
            val urlLike = parsed?.scheme != null || candidate.startsWith("//") || first in HOSTS || first.startsWith("www.") ||
                ('.' in first && ' ' !in first)
            if (!urlLike) return Source("search_query", candidate)
            if (parsed == null) throw Unsupported("Malformed video URL")
            if (parsed.scheme?.lowercase() != "https" || parsed.rawUserInfo != null) throw Unsupported("Only credential-free HTTPS video URLs are supported")
            if (parsed.port != -1) throw Unsupported("Video URLs with custom ports are not supported")
            val host = (parsed.host ?: "").lowercase().trimEnd('.')
            if (host !in HOSTS) throw Unsupported("Video URL host is not allowed")
            if (videoId(parsed, host) == null) throw Unsupported("URL does not identify a supported video")
            return Source("video_url", candidate)
        }

        /** The video's id in a link normalize took. */
        fun videoId(url: String): String = URI(url).let { videoId(it, (it.host ?: "").lowercase().trimEnd('.')) }
            ?: throw Unsupported("URL does not identify a supported video")

        private fun videoId(uri: URI, host: String): String? {
            val parts = (uri.path ?: "").split('/').filter { it.isNotEmpty() }
            return when {
                host == "youtu.be" -> parts.singleOrNull()
                (uri.path ?: "").trimEnd('/').lowercase() == "/watch" -> (uri.rawQuery ?: "").split('&')
                    .map { it.split('=', limit = 2) }.filter { it[0] == "v" && it.size == 2 && it[1].isNotEmpty() }
                    .singleOrNull()?.let { URLDecoder.decode(it[1], "UTF-8") }
                parts.size == 2 && parts[0].lowercase() in setOf("shorts", "embed", "live", "v") -> parts[1]
                else -> null
            }
        }
    }
}
