package audiostems.api

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalApiTest {
    private val root = Files.createTempDirectory("projects").toFile()
    private val store = ProjectStore(root)
    private val stem = "d14abeef-285c-4ac0-a104-3f90a66a0cb1"

    private fun project(id: String, created: String, status: String = "completed") = File(root, id).apply {
        mkdirs()
        File(this, "project.json").writeText(JSONObject()
            .put("project_id", id).put("input_type", "local_file").put("input_value", "0000000000000000.wav/Song.wav")
            .put("source_id", JSONObject.NULL).put("title", "Song $id").put("name", JSONObject.NULL).put("created_at", created)
            .put("job", JSONObject().put("job_id", "job-$id").put("status", status))
            .put("assets", JSONArray().put(JSONObject().put("asset_id", stem).put("asset_type", "stem")
                .put("stem_name", "vocals").put("media_format", "flac"))).toString())
    }

    private fun text(answer: Answer) = answer.body.use { String(it.readBytes()) }
    private fun body(value: JSONObject) = mapOf("X-Body" to URLEncoder.encode(value.toString(), "UTF-8"))
    private fun ids(api: LocalApi) = JSONArray(text(api.handle("GET", "/api/v1/projects"))).let { l -> (0 until l.length()).map { l.getJSONObject(it).getString("project_id") } }

    @Test
    fun `projects are listed in the user's order, then by creation, and renamed`() {
        val a = "00000000-0000-0000-0000-00000000000a"; val b = "00000000-0000-0000-0000-00000000000b"; val c = "00000000-0000-0000-0000-00000000000c"
        project(a, "2026-01-01T00:00:00Z"); project(b, "2026-01-02T00:00:00Z"); project(c, "2026-01-03T00:00:00Z")
        val api = LocalApi(store)
        assertEquals(listOf(a, b, c), ids(api))
        assertEquals(204, api.handle("PUT", "/api/v1/projects/order", headers = body(JSONObject().put("project_ids", JSONArray(listOf(c, a))))).status)
        assertEquals(listOf(c, a, b), ids(api))
        assertEquals(422, api.handle("PUT", "/api/v1/projects/order").status)
        val first = JSONArray(text(api.handle("GET", "/api/v1/projects"))).getJSONObject(0)
        assertEquals("completed", first.getString("job_status"))
        assertEquals(1.0, first.getDouble("progress"))
        assertEquals(204, api.handle("PATCH", "/api/v1/projects/$c", headers = body(JSONObject().put("name", " Mine "))).status)
        assertEquals("Mine", JSONObject(text(api.handle("GET", "/api/v1/projects/$c"))).getString("name"))
        api.handle("PATCH", "/api/v1/projects/$c", headers = body(JSONObject().put("name", "")))
        assertTrue(JSONObject(text(api.handle("GET", "/api/v1/projects/$c"))).isNull("name"))
        assertEquals(404, api.handle("GET", "/api/v1/projects/00000000-0000-0000-0000-000000000000").status)
        assertEquals(404, api.handle("GET", "/api/v1/projects/..").status)
        assertEquals(204, api.handle("DELETE", "/api/v1/projects/$b").status)
        assertEquals(listOf(c, a), ids(api))
    }

    @Test
    fun `a stem is served whole or by range, with its peaks`() {
        val dir = project("00000000-0000-0000-0000-00000000000a", "2026-01-01T00:00:00Z")
        File(dir, "$stem.flac").writeText("0123456789")
        File(dir, "$stem.1024.json").writeText("{\"levels\":[1]}")
        File(dir, "$stem.8192.json").writeText("{\"levels\":[8]}")
        val api = LocalApi(store)
        assertEquals("0123456789", text(api.handle("GET", "/api/v1/assets/$stem")))
        val part = api.handle("GET", "/api/v1/assets/$stem", headers = mapOf("Range" to "bytes=2-5"))
        assertEquals(206, part.status)
        assertEquals("bytes 2-5/10", part.headers["Content-Range"])
        assertEquals("audio/flac", part.mime)
        assertEquals("2345", text(part))
        assertEquals("789", text(api.handle("GET", "/api/v1/assets/$stem", headers = mapOf("range" to "bytes=7-"))))
        assertEquals(416, api.handle("GET", "/api/v1/assets/$stem", headers = mapOf("Range" to "bytes=10-")).status)
        assertEquals("{\"levels\":[1]}", text(api.handle("GET", "/api/v1/assets/$stem/waveform")))
        assertEquals("{\"levels\":[8]}", text(api.handle("GET", "/api/v1/assets/$stem/waveform", mapOf("points" to "8192"))))
        assertEquals(422, api.handle("GET", "/api/v1/assets/$stem/waveform", mapOf("points" to "../x")).status)
        assertEquals(404, api.handle("GET", "/api/v1/assets/00000000-0000-0000-0000-000000000000").status)
        // In the WebView the body starts at the file's start: the WebView skips to 2 itself, leaving 2345.
        val webView = LocalApi(store, skipsToRangeStart = true).handle("GET", "/api/v1/assets/$stem", headers = mapOf("Range" to "bytes=2-5"))
        assertEquals("bytes 2-5/10", webView.headers["Content-Range"])
        assertEquals("012345", text(webView))
    }

    @Test
    fun `an upload queues a project the page follows, and cancelling it removes it`() {
        var started = 0
        val api = LocalApi(store, picked = { name -> if (name == "Мой трек.mp3") "ID3 audio".byteInputStream() else null }, queued = { started++ })
        assertEquals(400, api.handle("POST", "/api/v1/uploads", headers = mapOf("X-Filename" to "other.mp3")).status)
        assertEquals(400, api.handle("POST", "/api/v1/uploads").status)
        val created = api.handle("POST", "/api/v1/uploads", headers = mapOf("X-Filename" to URLEncoder.encode("Мой трек.mp3", "UTF-8").replace("+", "%20")))
        assertEquals(202, created.status)
        assertEquals(1, started)
        val receipt = JSONObject(text(created))
        val batch = JSONObject(text(api.handle("GET", "/api/v1/batches/${receipt.getString("batch_id")}")))
        assertEquals("queued", batch.getString("status"))
        val project = store.all().single()
        assertEquals("Мой трек", project.getString("title"))
        assertEquals("0000000000000000.mp3/Мой трек.mp3", project.getString("input_value"))
        assertEquals("ID3 audio", File(store.dir(project.getString("project_id")), "source.mp3").readText())
        assertEquals(9, project.getLong("disk_bytes"))
        val source = project.getJSONArray("assets").getJSONObject(0)
        assertEquals("source_audio", source.getString("asset_type"))
        assertEquals("audio/mpeg", api.handle("GET", "/api/v1/assets/${source.getString("asset_id")}").mime)
        val queue = JSONArray(text(api.handle("GET", "/api/v1/queue")))
        assertEquals(receipt.getJSONArray("job_ids").getString(0), queue.getJSONObject(0).getString("job_id"))
        assertEquals("deleted", JSONObject(text(api.handle("POST", "/api/v1/jobs/${receipt.getJSONArray("job_ids").getString(0)}/cancel"))).getString("state"))
        assertEquals(emptyList(), ids(api))
    }

    @Test
    fun `a running separation is asked to stop and cannot be deleted, a finished one cannot be cancelled`() {
        val a = "00000000-0000-0000-0000-00000000000a"; val b = "00000000-0000-0000-0000-00000000000b"
        project(a, "2026-01-01T00:00:00Z", status = "separating"); project(b, "2026-01-02T00:00:00Z")
        val api = LocalApi(store)
        assertEquals(409, api.handle("DELETE", "/api/v1/projects/$a").status)
        assertNull(store.read(a)!!.opt("cancel_requested"))
        assertEquals("cancelling", JSONObject(text(api.handle("POST", "/api/v1/jobs/job-$a/cancel"))).getString("state"))
        assertTrue(store.read(a)!!.getBoolean("cancel_requested"))
        assertEquals(409, api.handle("POST", "/api/v1/jobs/job-$b/cancel").status)
        assertEquals(404, api.handle("POST", "/api/v1/jobs/none/cancel").status)
    }

    @Test
    fun `a cancelled or failed project with its source is queued again, others are refused`() {
        val a = "00000000-0000-0000-0000-00000000000a"; val b = "00000000-0000-0000-0000-00000000000b"; val c = "00000000-0000-0000-0000-00000000000c"
        project(a, "2026-01-01T00:00:00Z", status = "cancelled"); project(b, "2026-01-02T00:00:00Z", status = "failed"); project(c, "2026-01-03T00:00:00Z")
        store.update(a) { it.put("source", "source.mp3").put("cancel_requested", true).put("progress", 0.4) }
        File(store.dir(a), "source.mp3").writeText("audio")
        var started = 0
        val api = LocalApi(store, queued = { started++ })
        assertEquals(202, api.handle("POST", "/api/v1/projects/$a/separate").status)
        val queued = store.read(a)!!
        assertEquals("queued", queued.getJSONObject("job").getString("status"))
        assertEquals(0.0, queued.getDouble("progress"))
        assertNull(queued.opt("cancel_requested"))
        assertEquals(1, started)
        assertEquals(409, api.handle("POST", "/api/v1/projects/$a/separate").status) // already queued
        assertEquals(409, api.handle("POST", "/api/v1/projects/$b/separate").status) // no source
        assertEquals(409, api.handle("POST", "/api/v1/projects/$c/separate").status) // completed
        assertEquals(404, api.handle("POST", "/api/v1/projects/00000000-0000-0000-0000-00000000000d/separate").status)
    }

    @Test
    fun `files picked under one name are read in turn, and the last one again`() {
        val waiting = java.util.ArrayDeque(listOf("first", "second"))
        assertEquals(listOf("first", "second", "second"), List(3) { next(waiting) })
    }

    @Test
    fun `a project's stems are shared under the project's name, a project without stems is refused`() {
        val a = "00000000-0000-0000-0000-00000000000a"; val b = "00000000-0000-0000-0000-00000000000b"
        project(a, "2026-01-01T00:00:00Z")
        store.update(a) { it.put("name", "AC/DC: Live?") }
        File(store.dir(a), "$stem.flac").writeText("fLaC")
        File(root, b).mkdirs(); File(root, "$b/project.json").writeText(store.read(a)!!.put("project_id", b).put("assets", JSONArray()).toString())
        val shared = mutableListOf<Pair<File, String>>()
        val api = LocalApi(store, share = { shared += it })
        assertEquals(204, api.handle("POST", "/api/v1/projects/$a/share").status)
        assertEquals(listOf(File(store.dir(a), "$stem.flac") to "AC_DC_ Live_ - vocals.flac"), shared)
        assertEquals(409, api.handle("POST", "/api/v1/projects/$b/share").status)
    }

    private fun wav(file: File, channels: Int = 2, rate: Int = 48000) = file.apply {
        val head = java.nio.ByteBuffer.allocate(48).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        head.put("RIFF".toByteArray()).putInt(40).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
            .putInt(rate).putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(4)
        writeBytes(head.array())
    }

    @Test
    fun `an export is kept as FLAC under the desktop's names, the next number when taken, and a non-WAV refused`() {
        val a = "00000000-0000-0000-0000-00000000000a"
        project(a, "2026-01-01T00:00:00Z")
        store.update(a) { it.put("name", "Live: A/B") }
        val saved = mutableListOf<Triple<String, Int, String>>()
        val body = File(root, "body")
        val api = LocalApi(store, bodies = { if (it == "b1") body else null }, exported = { it in saved.map { s -> s.third } },
            saveExport = { wav, rate, name -> saved += Triple(wav.name, rate, name) })
        fun post(query: Map<String, String>) = wav(body).let { api.handle("POST", "/api/v1/projects/$a/exports", query, mapOf("X-Body-File" to "b1")) }
        val first = JSONObject(text(post(mapOf("kind" to "mix"))))
        assertEquals("Live_ A_B — mix.flac", first.getString("name"))
        assertEquals(1, first.getInt("number"))
        assertTrue(!body.exists()) // the body file goes after the request
        assertEquals("Live_ A_B — mix 2.flac", JSONObject(text(post(mapOf("kind" to "mix")))).getString("name"))
        assertEquals("Live_ A_B — raw take 2.flac", JSONObject(text(post(mapOf("kind" to "raw", "number" to "2")))).getString("name"))
        assertEquals(listOf(48000), saved.map { it.second }.distinct())
        wav(body, channels = 1)
        assertEquals(415, api.handle("POST", "/api/v1/projects/$a/exports", mapOf("kind" to "mix"), mapOf("X-Body-File" to "b1")).status)
        assertEquals(415, api.handle("POST", "/api/v1/projects/$a/exports", mapOf("kind" to "mix")).status)
        assertEquals(422, post(mapOf("kind" to "other")).status)
    }

    @Test
    fun `typed songs and links become one batch of queued projects, and a refused link refuses the batch, with its message`() {
        var started = 0
        val sources = { line: String -> if (line.startsWith("http://")) throw IllegalArgumentException("Only credential-free HTTPS video URLs are supported")
            else (if (line.startsWith("https://")) "video_url" else "search_query") to line.trim() }
        val api = LocalApi(store, queued = { started++ }, sources = sources)
        val refused = api.handle("POST", "/api/v1/batches", headers = body(JSONObject().put("inputs", JSONArray(listOf("Song", "http://youtu.be/x")))))
        assertEquals(422, refused.status)
        assertEquals("Only credential-free HTTPS video URLs are supported", JSONObject(text(refused)).getJSONObject("error").getString("message"))
        assertEquals(emptyList(), ids(api))
        val created = api.handle("POST", "/api/v1/batches", headers = body(JSONObject().put("inputs", JSONArray(listOf("Artist — Song", "https://youtu.be/x")))))
        assertEquals(202, created.status)
        assertEquals(1, started)
        val receipt = JSONObject(text(created))
        assertEquals(2, receipt.getJSONArray("job_ids").length())
        val batch = JSONObject(text(api.handle("GET", "/api/v1/batches/${receipt.getString("batch_id")}")))
        assertEquals("queued", batch.getString("status"))
        assertEquals(2, batch.getJSONArray("jobs").length())
        assertEquals(setOf("search_query", "video_url"), store.all().map { it.getString("input_type") }.toSet())
        val queue = JSONArray(text(api.handle("GET", "/api/v1/queue")))
        assertEquals(listOf("Artist — Song", "https://youtu.be/x"), (0 until queue.length()).map { queue.getJSONObject(it).getString("title") })
        assertEquals(404, LocalApi(store).handle("POST", "/api/v1/batches", headers = body(JSONObject().put("inputs", JSONArray(listOf("Song"))))).status)
    }

    @Test
    fun `plugins are installed, switched, set and keep a project's data, as on the desktop`() {
        val a = "00000000-0000-0000-0000-00000000000a"
        project(a, "2026-01-01T00:00:00Z")
        val manifests = listOf(JSONObject().put("id", "trim").put("name", "Trim").put("permissions", JSONArray().put("playback")))
        val api = LocalApi(store, catalog = { manifests })
        fun list() = JSONArray(text(api.handle("GET", "/api/v1/plugins"))).getJSONObject(0)
        assertEquals(false, list().getBoolean("installed"))
        assertEquals(409, api.handle("GET", "/api/v1/projects/$a/plugins/trim").status)
        assertEquals(true, JSONObject(text(api.handle("PUT", "/api/v1/plugins/trim", headers = body(JSONObject().put("enabled", true))))).getBoolean("enabled"))
        assertEquals(204, api.handle("PUT", "/api/v1/projects/$a/plugins/trim", headers = body(JSONObject().put("data", JSONObject().put("start", 2)))).status)
        assertEquals(2, JSONObject(text(api.handle("GET", "/api/v1/projects/$a/plugins/trim"))).getJSONObject("data").getInt("start"))
        val big = JSONObject().put("data", JSONObject().put("x", "y".repeat(70_000)))
        assertEquals(413, api.handle("PUT", "/api/v1/projects/$a/plugins/trim", headers = body(big)).status)
        api.handle("POST", "/api/v1/plugins/trim/error", headers = body(JSONObject().put("message", "broke")))
        assertEquals(false, list().getBoolean("enabled"))
        assertEquals("broke", list().getString("error"))
        api.handle("PUT", "/api/v1/plugins/trim/settings", headers = body(JSONObject().put("settings", JSONObject().put("k", 1))))
        assertEquals(1, list().getJSONObject("settings").getInt("k"))
        assertEquals(404, api.handle("PUT", "/api/v1/plugins/other", headers = body(JSONObject().put("enabled", true))).status)
        assertEquals(204, api.handle("DELETE", "/api/v1/plugins/trim").status)
        assertEquals(false, list().getBoolean("installed"))
        assertTrue(!File(store.dir(a), "plugins/trim.json").exists()) // its data in every project goes with it
    }
}
