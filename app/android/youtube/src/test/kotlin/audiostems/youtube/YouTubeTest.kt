package audiostems.youtube

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class YouTubeTest {
    /** A connection that answers [body] for [url] and records the request. */
    private class Fake(url: URL, private val body: (URL, String) -> ByteArray) : HttpURLConnection(url) {
        val sent = ByteArrayOutputStream()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getOutputStream() = sent
        override fun getResponseCode() = 200
        override fun getInputStream() = ByteArrayInputStream(body(url, sent.toString()))
    }

    @Test
    fun `text is a search, a YouTube video link is a link, other links are refused as on the desktop`() {
        assertEquals("search_query", YouTube.normalize("  Artist — Song  ").kind)
        assertEquals("Artist — Song", YouTube.normalize("  Artist — Song  ").value)
        for (link in listOf("https://www.youtube.com/watch?v=abc123", "https://youtu.be/abc123", "https://m.youtube.com/shorts/abc123", "https://youtube.com/embed/abc123"))
            assertEquals("video_url", YouTube.normalize(link).kind, link)
        assertEquals("abc123", YouTube.videoId("https://www.youtube.com/watch?list=x&v=abc123"))
        assertEquals("abc123", YouTube.videoId("https://youtu.be/abc123"))
        val refused = mapOf(
            "http://www.youtube.com/watch?v=abc" to "Only credential-free HTTPS video URLs are supported",
            "https://user@youtube.com/watch?v=abc" to "Only credential-free HTTPS video URLs are supported",
            "https://youtube.com:8443/watch?v=abc" to "Video URLs with custom ports are not supported",
            "https://example.com/watch?v=abc" to "Video URL host is not allowed",
            "example.com/song" to "Only credential-free HTTPS video URLs are supported",
            "https://www.youtube.com/channel/abc" to "URL does not identify a supported video",
            "" to "Input cannot be empty")
        for ((link, message) in refused) assertEquals(message, assertFailsWith<Unsupported>(link) { YouTube.normalize(link) }.message)
    }

    @Test
    fun `a search lists the videos in order, wherever YouTube nests them`() {
        val answer = JSONObject().put("contents", JSONObject().put("sections", JSONArray()
            .put(JSONObject().put("adRenderer", JSONObject()))
            .put(JSONObject().put("items", JSONArray()
                .put(JSONObject().put("videoRenderer", JSONObject().put("videoId", "first").put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "First"))))))
                .put(JSONObject().put("videoRenderer", JSONObject().put("videoId", "second").put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Second"))))))))))
        var asked = ""
        val videos = YouTube { url -> Fake(url) { _, sent -> asked = sent; answer.toString().toByteArray() } }.search("a song")
        assertEquals(listOf("first", "second"), videos.map { it.id })
        assertEquals("First", videos[0].title)
        assertEquals("a song", JSONObject(asked).getString("query"))
    }

    @Test
    fun `the audio is the best webm, else another audio stream, fetched in parts`() {
        val bytes = ByteArray(25 * 1024 * 1024) { (it % 251).toByte() }
        fun player(vararg formats: JSONObject) = JSONObject().put("playabilityStatus", JSONObject().put("status", "OK"))
            .put("videoDetails", JSONObject().put("title", "A Song")).put("streamingData", JSONObject().put("adaptiveFormats", JSONArray(formats.toList())))
        fun format(mime: String, bitrate: Int, url: String) = JSONObject().put("mimeType", mime).put("bitrate", bitrate).put("url", url).put("contentLength", "${bytes.size}")
        val ranges = mutableListOf<String>()
        fun youtube(answer: JSONObject) = YouTube { url -> Fake(url) { u, sent ->
            if (u.path.endsWith("/player")) (if (sent.contains("\"WEB\"")) "{\"responseContext\":{\"visitorData\":\"v1\"}}" else answer.toString().also { assertTrue("\"visitorData\":\"v1\"" in sent) }).toByteArray()
            else { val r = u.query!!.substringAfter("range=").split('-').map(String::toInt); ranges += "${u.host}:${r[0]}-${r[1]}"; bytes.copyOfRange(r[0], r[1] + 1) }
        } }
        val folder = Files.createTempDirectory("youtube").toFile()
        val (title, file) = youtube(player(format("video/webm", 9000, "https://v/x?a=1"), format("audio/webm; codecs=\"opus\"", 50, "https://low/x?a=1"),
            format("audio/webm; codecs=\"opus\"", 160, "https://best/x?a=1"), format("audio/mp4", 260, "https://mp4/x?a=1"))).download("id", folder)
        assertEquals("A Song", title)
        assertEquals("source.webm", file.name)
        assertTrue(bytes.contentEquals(file.readBytes()))
        assertEquals(listOf("best:0-10485759", "best:10485760-20971519", "best:20971520-26214399"), ranges)
        val (_, other) = youtube(player(format("audio/mp4", 128, "https://mp4/x?a=1"))).download("id", folder)
        assertEquals("source.m4a", other.name)
        assertFailsWith<java.io.IOException> { youtube(player(format("video/mp4", 1, "https://v/x?a=1"))).download("id", folder) }
    }

    @Test
    fun `live - a search finds a video and its audio downloads`() {
        if (System.getenv("AUDIO_STEMS_LIVE_YOUTUBE") != "1") return // opt-in: needs the internet and YouTube
        val youtube = YouTube()
        val video = youtube.search("Kevin MacLeod Sneaky Snitch").first()
        val (title, file) = youtube.download(video.id, Files.createTempDirectory("live").toFile())
        println("live: ${video.id} «$title» ${file.name} ${file.length()} bytes")
        assertTrue(file.length() > 100_000)
    }
}
