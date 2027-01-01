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
    fun `health tells the page whether songs can be searched`() {
        assertEquals(false, JSONObject(text(LocalApi(store).handle("GET", "/api/v1/health"))).getBoolean("search"))
        val searching = LocalApi(store, sources = { "search_query" to it })
        assertEquals(true, JSONObject(text(searching.handle("GET", "/api/v1/health"))).getBoolean("search"))
    }

    @Test
    fun `updates list the newer releases newest first, each with its APK only from the project, and a failed check says so`() {
        val page = "https://github.com/sergeypolevich/separate-music-instruments/releases"
        fun release(tag: String, url: String = "$page/tag/$tag", apk: String? = null, draft: Boolean = false) = JSONObject()
            .put("tag_name", tag).put("name", "Version $tag").put("body", "notes").put("html_url", url).put("draft", draft)
            .put("published_at", "2027-01-01T00:00:00Z").put("assets", JSONArray().apply {
                if (apk != null) put(JSONObject().put("name", "Einspila-Android.apk").put("browser_download_url", apk))
            })
        val list = JSONArray().put(release("v32")).put(release("v33")).put(release("v33.1"))
            .put(release("v34", apk = "$page/download/v34/Einspila-Android.apk"))
            .put(release("v35", apk = "https://example.com/Einspila-Android.apk")).put(release("v36", draft = true))
            .put(release("v37", url = "https://github.com/someone/else/releases/tag/v37"))
        val answer = JSONObject(text(LocalApi(store, version = "33", releases = { list.toString() }).handle("GET", "/api/v1/updates")))
        val newer = answer.getJSONArray("releases").let { r -> (0 until r.length()).map(r::getJSONObject) }
        assertEquals(listOf("v35", "v34", "v33.1"), newer.map { it.getString("tag_name") })
        assertEquals(listOf(null, "$page/download/v34/Einspila-Android.apk", null), newer.map { it.opt("apk").takeIf { a -> a != JSONObject.NULL } })
        assertEquals("33", answer.getString("current"))
        assertEquals(503, LocalApi(store).handle("GET", "/api/v1/updates").status)
    }

    @Test
    fun `practice time adds up per day and song, keeps takes once and stays after the project`() {
        val api = LocalApi(store)
        val send = { extra: JSONObject -> api.handle("POST", "/api/v1/practice", headers = body(JSONObject()
            .put("project_id", "p-1").put("title", "Song").put("day", "2026-12-31").also { o -> extra.keys().forEach { o.put(it, extra.get(it)) } })).status }
        assertEquals(204, send(JSONObject().put("playing", 30)))
        assertEquals(204, send(JSONObject().put("playing", 12.5).put("recording", 17.5).put("title", "Song (live)")))
        val take = JSONObject().put("at", "2027-01-01T10:00:00.000Z").put("part", "bass").put("on_time", 0.62).put("right_notes", JSONObject.NULL)
        assertEquals(204, send(JSONObject().put("day", "2027-01-01").put("playing", 5).put("take", take)))
        assertEquals(204, send(JSONObject().put("day", "2027-01-01").put("take", take))) // the same take again: once
        val history = JSONObject(text(api.handle("GET", "/api/v1/practice")))
        val days = history.getJSONArray("days")
        assertEquals(2, days.length())
        assertEquals("Song (live)", days.getJSONObject(0).getString("title"))
        assertEquals(42.5, days.getJSONObject(0).getDouble("playing"))
        assertEquals(17.5, days.getJSONObject(0).getDouble("recording"))
        assertEquals(1, history.getJSONArray("takes").length())
        assertTrue(history.getJSONArray("takes").getJSONObject(0).isNull("right_notes"))
        for (bad in listOf(JSONObject().put("playing", -1), JSONObject().put("playing", 3601), JSONObject().put("day", "31.12.2026"),
                JSONObject().put("project_id", "../x"), JSONObject().put("take", JSONObject().put("at", "now").put("part", "bass")),
                JSONObject().put("take", JSONObject(take.toString()).put("on_time", 2))))
            assertEquals(422, send(bad), bad.toString())
    }

    @Test
    fun `sets of songs keep their order and lose a deleted project`() {
        val a = "00000000-0000-0000-0000-00000000000a"; val b = "00000000-0000-0000-0000-00000000000b"
        project(a, "2026-01-01T00:00:00Z"); project(b, "2026-01-02T00:00:00Z")
        val api = LocalApi(store)
        val sets = { JSONArray(text(api.handle("GET", "/api/v1/sets"))) }
        assertEquals(0, sets().length())
        val set = JSONObject(text(api.handle("POST", "/api/v1/sets", headers = body(JSONObject().put("name", "  Band   A ")))))
        val id = set.getString("set_id")
        assertEquals("Band A", set.getString("name"))
        assertEquals(204, api.handle("PUT", "/api/v1/sets/$id/songs", headers = body(JSONObject().put("project_ids", JSONArray(listOf(b, a))))).status)
        assertEquals(204, api.handle("PATCH", "/api/v1/sets/$id", headers = body(JSONObject().put("name", "Rehearsal"))).status)
        assertEquals("Rehearsal", sets().getJSONObject(0).getString("name"))
        assertEquals(listOf(b, a), sets().getJSONObject(0).getJSONArray("project_ids").let { l -> (0 until l.length()).map(l::getString) })
        assertEquals(listOf(a, b), ids(api)) // the library's order stays
        for (wrong in listOf(listOf(a, a), listOf("00000000-0000-0000-0000-000000000000")))
            assertEquals(409, api.handle("PUT", "/api/v1/sets/$id/songs", headers = body(JSONObject().put("project_ids", JSONArray(wrong)))).status)
        assertEquals(422, api.handle("POST", "/api/v1/sets", headers = body(JSONObject().put("name", "  "))).status)
        assertEquals(404, api.handle("DELETE", "/api/v1/sets/unknown").status)
        api.handle("DELETE", "/api/v1/projects/$b")
        assertEquals(listOf(a), sets().getJSONObject(0).getJSONArray("project_ids").let { l -> (0 until l.length()).map(l::getString) })
        val shared = mutableListOf<Pair<File, String>>()
        val sharing = LocalApi(store, share = { shared += it })
        val content = JSONObject().put("format", "audiostems-set").put("version", 1).put("name", "Rehearsal").put("songs", JSONArray())
        assertEquals(200, sharing.handle("POST", "/api/v1/sets/$id/file", headers = body(content)).status)
        assertEquals("Rehearsal.audiostems", shared.single().second)
        assertEquals("audiostems-set", JSONObject(shared.single().first.readText()).getString("format"))
        assertEquals(422, sharing.handle("POST", "/api/v1/sets/$id/file", headers = body(JSONObject().put("format", "x"))).status)
        assertEquals(204, api.handle("DELETE", "/api/v1/sets/$id").status)
        assertEquals(0, sets().length())
        assertEquals(listOf(a), ids(api))
    }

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
        assertEquals("e2cad3a1d91773d5.mp3/Мой трек.mp3", project.getString("input_value")) // SHA-256 of the content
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
    fun `improving the quality is refused on a phone without the memory, before anything is queued`() {
        val a = "00000000-0000-0000-0000-00000000000a"
        project(a, "2026-01-01T00:00:00Z")
        store.update(a) { it.put("source", "source.mp3").put("audio_seconds", 10.0) }
        File(store.dir(a), "source.mp3").writeText("audio")
        var started = 0
        val small = LocalApi(store, queued = { started++ }, memory = { 3_900_000_000L }) // the POCO: 3.6 GiB
        val offered = JSONObject(text(small.handle("GET", "/api/v1/projects/$a"))).getJSONObject("upgrade")
        assertEquals("none", offered.getString("status"))
        assertTrue(offered.isNull("estimate_seconds")) // no time for what cannot run here
        val refused = small.handle("POST", "/api/v1/projects/$a/upgrade")
        assertEquals(409, refused.status)
        assertEquals("This phone has 4 GB of memory; improving the quality needs 8 GB",
            JSONObject(text(refused)).getJSONObject("error").getString("message"))
        assertNull(store.read(a)!!.opt("upgrade_job"))
        assertEquals(0, started)

        val api = LocalApi(store, queued = { started++ }, memory = { 7_700_000_000L }) // an 8 GB phone
        assertEquals(202, api.handle("POST", "/api/v1/projects/$a/upgrade").status)
        assertEquals(1, started)
        val item = JSONArray(text(api.handle("GET", "/api/v1/queue"))).getJSONObject(0)
        assertEquals("upgrade", item.getString("kind")); assertEquals(400L, item.getLong("eta_seconds"))
        assertEquals("deleted", JSONObject(text(api.handle("DELETE", "/api/v1/projects/$a/upgrade"))).getString("state"))
        assertEquals(409, api.handle("DELETE", "/api/v1/projects/$a/upgrade").status)
        store.update(a) { it.getJSONObject("job").put("separation_options", JSONObject().put("model_name", "bs_roformer_sw")) }
        assertEquals(409, api.handle("POST", "/api/v1/projects/$a/upgrade").status) // already the best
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
        assertEquals("Music/Einspila", first.getString("folder"))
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

    @Test
    fun `a plugin that is part of the app keeps settings and data without being installed`() {
        val a = "00000000-0000-0000-0000-00000000000a"
        project(a, "2026-01-01T00:00:00Z")
        val manifests = listOf(JSONObject().put("id", "beat-grid").put("name", "Beat grid").put("builtin", true))
        val api = LocalApi(store, catalog = { manifests })
        assertEquals(200, api.handle("GET", "/api/v1/projects/$a/plugins/beat-grid").status)
        val saved = JSONObject(text(api.handle("PUT", "/api/v1/plugins/beat-grid/settings", headers = body(JSONObject().put("settings", JSONObject().put("show", false))))))
        assertEquals(false, saved.getJSONObject("settings").getBoolean("show"))
        assertEquals(true, saved.getBoolean("builtin"))
    }

    @Test
    fun `storage counts and cleans files no project uses and temporary ones, never a project's own`() {
        val a = "00000000-0000-0000-0000-00000000000a"
        val dir = project(a, "2026-01-01T00:00:00Z")
        store.update(a) { it.put("source", "source.webm") }
        fun put(file: File, size: Int) = file.apply { parentFile.mkdirs(); writeBytes(ByteArray(size)) }
        val own = listOf(put(File(dir, "source.webm"), 100), put(File(dir, "$stem.flac"), 200), put(File(dir, "$stem.1024.json"), 10),
            put(File(dir, "plugins/trim.json"), 5), put(File(dir, "chords.json"), 5), File(root, "plugins.json").apply { writeText("{}") }, File(root, "order.json").apply { writeText("[]") },
            put(File(root, "notes/readme.txt"), 7)) // a folder not named as a project is left alone
        val unused = listOf(put(File(dir, "old.wav"), 1000), put(File(root, "00000000-0000-0000-0000-00000000000f/source.mp3"), 2000))
        unused.forEach { it.setLastModified(0); it.parentFile.setLastModified(0) }
        val cache = Files.createTempDirectory("cache").toFile()
        val temporary = listOf(put(File(dir, "work/decoded.wav"), 400), put(File(dir, "$stem.flac.part"), 30), put(File(cache, "bodies/x"), 50))
        val fresh = put(File(root, "00000000-0000-0000-0000-00000000000e/source.mp3"), 70) // an upload in progress
        val api = LocalApi(store, temp = cache, models = { 84L })
        val report = JSONObject(text(api.handle("GET", "/api/v1/storage")))
        assertEquals(3000, report.getLong("unused_bytes"))
        assertEquals(480, report.getLong("temp_bytes"))
        assertEquals(84, report.getLong("models_bytes"))
        assertEquals(false, report.getBoolean("busy"))
        assertEquals(409, api.handle("POST", "/api/v1/storage/cleanup", headers = body(JSONObject().put("confirmed", false))).status)
        val cleaned = api.handle("POST", "/api/v1/storage/cleanup", headers = body(JSONObject().put("confirmed", true)))
        assertEquals(3480, JSONObject(text(cleaned)).getLong("freed_bytes"))
        assertTrue((own + fresh).all { it.isFile })
        assertTrue((unused + temporary).none { it.exists() })
        assertTrue(!File(root, "00000000-0000-0000-0000-00000000000f").exists() && !File(dir, "work").exists())
        store.update(a) { it.getJSONObject("job").put("status", "separating") }
        assertEquals(409, api.handle("POST", "/api/v1/storage/cleanup", headers = body(JSONObject().put("confirmed", true))).status)
    }

    @Test
    fun `reports carry only the version, the platform, the stage and a cleaned error, and only when sent`() {
        val a = "00000000-0000-0000-0000-00000000000a"; val b = "00000000-0000-0000-0000-00000000000b"
        project(a, "2026-01-01T00:00:00Z", status = "failed")
        project(b, "2026-01-02T00:00:00Z")
        store.update(a) { it.put("name", "My Mix").getJSONObject("job").put("current_stage", "Separating")
            .put("error_summary", "Song $a failed in My Mix: token=abc123, Bearer xyz") }
        val sent = mutableListOf<JSONObject>()
        var online = true
        val api = LocalApi(store, version = "3", sendReport = { if (online) sent += it else throw java.io.IOException("offline") })
        val expected = JSONObject().put("kind", "error_report").put("version", "3").put("platform", "android").put("stage", "separating")
            .put("message", "… failed in …: token=***, Bearer ***")
        assertEquals(expected.toString(), JSONObject(text(api.handle("GET", "/api/v1/projects/$a/report"))).toString())
        assertEquals(409, api.handle("GET", "/api/v1/projects/$b/report").status)
        assertEquals(204, api.handle("POST", "/api/v1/reports", headers = body(JSONObject().put("kind", "error_report").put("project_id", a))).status)
        assertEquals(listOf(expected.toString()), sent.map { it.toString() })
        online = false
        assertEquals(502, api.handle("POST", "/api/v1/reports", headers = body(JSONObject().put("kind", "error_report").put("project_id", a))).status)
        assertEquals(422, api.handle("POST", "/api/v1/reports", headers = body(JSONObject().put("kind", "other"))).status)
        val question = JSONObject(text(api.handle("GET", "/api/v1/reports/install")))
        assertEquals(true, question.getBoolean("ask"))
        assertEquals("install_ok", question.getJSONObject("report").getString("kind"))
        assertEquals(204, api.handle("POST", "/api/v1/reports", headers = body(JSONObject().put("kind", "install_ok").put("send", false))).status)
        assertEquals(false, JSONObject(text(api.handle("GET", "/api/v1/reports/install"))).getBoolean("ask"))
        assertEquals(1, sent.size) // declined: nothing sent
    }

    @Test
    fun `a plugin keeps its files for a project within its space, as the desktop's takes`() {
        val a = "00000000-0000-0000-0000-00000000000a"
        project(a, "2026-01-01T00:00:00Z")
        val manifests = listOf(JSONObject().put("id", "practice").put("permissions", JSONArray().put("input")).put("storage_mb", 1),
            JSONObject().put("id", "trim").put("permissions", JSONArray()))
        val cache = Files.createTempDirectory("bodies").toFile()
        val api = LocalApi(store, catalog = { manifests }, bodies = { File(cache, it).takeIf(File::isFile) })
        val files = "/api/v1/projects/$a/plugins/practice/files"
        fun put(name: String, size: Int): Answer {
            File(cache, "b").writeBytes(ByteArray(size))
            return api.handle("PUT", "$files/$name", headers = mapOf("X-Body-File" to "b"))
        }
        assertEquals(409, api.handle("GET", files).status) // not installed
        api.handle("PUT", "/api/v1/plugins/practice", headers = body(JSONObject().put("enabled", true)))
        api.handle("PUT", "/api/v1/plugins/trim", headers = body(JSONObject().put("enabled", true)))
        assertEquals(409, api.handle("GET", "/api/v1/projects/$a/plugins/trim/files").status) // keeps no files
        assertEquals(204, put("take-1-0.wav", 600_000).status)
        assertTrue(!File(cache, "b").exists()) // the body is gone after the request
        assertEquals(413, put("take-2-0.wav", 600_000).status) // 1 MB in all
        assertEquals(204, put("take-1-0.wav", 700_000).status) // replacing one counts its new size only
        assertEquals(400, put("Take.WAV", 10).status)
        val listed = JSONObject(text(api.handle("GET", files)))
        assertEquals(1048576, listed.getLong("limit_bytes"))
        assertEquals(mapOf<String, Any?>("name" to "take-1-0.wav", "bytes" to 700_000), listed.getJSONArray("files").let { assertEquals(1, it.length()); it.getJSONObject(0).toMap() })
        assertEquals(700_000, api.handle("GET", "$files/take-1-0.wav").body.use { it.readBytes().size })
        assertEquals(404, api.handle("GET", "$files/take-9-0.wav").status)
        assertEquals(204, api.handle("DELETE", "$files/take-1-0.wav").status)
        assertEquals(0, JSONObject(text(api.handle("GET", files))).getJSONArray("files").length())
        put("take-3-0.wav", 10)
        api.handle("DELETE", "/api/v1/plugins/practice")
        assertTrue(!File(store.dir(a), "plugins/practice").exists()) // uninstalled: its files go too
    }
}
