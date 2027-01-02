package audiostems.api

import audiostems.engine.Core
import audiostems.engine.Roformer
import audiostems.engine.Spectrogram.BINS
import audiostems.engine.Spectrogram.FRAMES
import audiostems.engine.Spectrogram.SEGMENT
import audiostems.engine.WavSource
import audiostems.engine.WavWriter
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkerTest {
    private val root = Files.createTempDirectory("projects").toFile()
    private val store = ProjectStore(root)
    private val logFile = File(Files.createTempDirectory("logs").toFile(), "app.jsonl")
    private fun events() = logFile.readLines().map(::JSONObject)

    /** 0.5 s of silence, then 1.5 s of a 440 Hz tone at half scale, at 48 kHz as an Opus file decodes. */
    private val decode = { _: File, out: File ->
        WavWriter(out, 48000).use { w ->
            val left = FloatArray(96000) { i -> if (i < 24000) 0f else (0.5 * sin(2 * PI * 440 * i / 48000)).toFloat() }
            w.write(left, left.copyOf(), left.size)
        }
        48000
    }

    /** Stem s of htdemucs's order (drums, bass, other, vocals) is the song times s + 1. */
    private val core = {
        Core { _, mix ->
            FloatArray(4 * 4 * BINS * FRAMES) to FloatArray(4 * 2 * SEGMENT) { i ->
                val s = i / (2 * SEGMENT); val c = i / SEGMENT % 2
                (s + 1) * mix[c * SEGMENT + i % SEGMENT]
            }
        }
    }

    private fun queued() = store.create("Song.opus", "opus".byteInputStream()).getString("project_id")

    private fun peak(file: File) = WavSource(file).use { s ->
        val l = FloatArray(s.frames); val r = FloatArray(s.frames)
        s.read(0, s.frames, l, r, 0)
        l.indices.maxOf { maxOf(abs(l[it]), abs(r[it])) }
    }

    /** BS-RoFormer's masks of 1 + 0j: each of the six stems is the song. */
    private val unit = { { _: FloatArray -> FloatArray(Roformer.STEMS * Roformer.FRAMES * Roformer.FEATURES) { i -> if (i % 2 == 0) 1f else 0f } } }

    @Test
    fun `an improvement replaces the four stems by BS-RoFormer's six, and a failed or cancelled one keeps them`() {
        val id = queued()
        Worker(store, decode, core).runNext()
        val before = store.read(id)!!.getJSONArray("assets").let { a -> (0 until a.length()).map(a::getJSONObject) }.filter { it.getString("asset_type") == "stem" }
        store.update(id) { it.put("upgrade_job", JSONObject().put("status", "queued")) }
        assertTrue(Worker(store, decode, core, masks = { throw OutOfMemoryError() }).runNext())
        assertEquals("failed", store.read(id)!!.getJSONObject("upgrade_job").getString("status"))
        assertEquals(before.toString(), store.read(id)!!.getJSONArray("assets").let { a -> (0 until a.length()).map(a::getJSONObject) }
            .filter { it.getString("asset_type") == "stem" }.toString())

        store.update(id) { it.put("upgrade_job", JSONObject().put("status", "queued")) }
        var progress = 0.0
        assertTrue(Worker(store, decode, core, log = EventLog(logFile), masks = unit).also {
            assertEquals(id, it.nextUpgrade()!!.getString("project_id"))
        }.runNext())
        val project = store.read(id)!!
        assertEquals("done", project.getJSONObject("upgrade_job").getString("status"))
        assertEquals("bs_roformer_sw", project.getJSONObject("job").getJSONObject("separation_options").getString("model_name"))
        val stems = (0 until project.getJSONArray("assets").length()).map(project.getJSONArray("assets")::getJSONObject).filter { it.getString("asset_type") == "stem" }
        assertEquals(listOf("vocals", "drums", "bass", "guitar", "piano", "other"), stems.map { it.getString("stem_name") })
        // six equal stems of the song (peak 0.5): one gain keeps them at the song's level
        assertEquals(0.5f, peak(File(store.dir(id), "${stems[3].getString("asset_id")}.wav")), 2e-3f)
        for (old in before) assertTrue(store.dir(id)!!.listFiles()!!.none { it.name.startsWith(old.getString("asset_id")) })
        assertEquals("upgrade_completed", events().last().getString("event"))
        assertFalse(Worker(store, decode, core, masks = unit).runNext())

        store.update(id) { it.put("upgrade_job", JSONObject().put("status", "queued")).getJSONObject("job").remove("separation_options") }
        Worker(store, decode, core, masks = { { f -> store.update(id) { it.getJSONObject("upgrade_job").put("cancel_requested", true) }; unit()(f) } }).runNext()
        assertNull(store.read(id)!!.opt("upgrade_job"))
        assertEquals(6, store.read(id)!!.getJSONArray("assets").let { a -> (0 until a.length()).count { a.getJSONObject(it).getString("asset_type") == "stem" } })
    }

    @Test
    fun `a queued project is separated into stems with one gain, its start and its peaks`() {
        val id = queued()
        assertTrue(Worker(store, decode, core, log = EventLog(logFile)).runNext())
        assertFalse(Worker(store, decode, core).runNext())
        val project = store.read(id)!!
        val (started, completed) = events()
        assertEquals(listOf("separation_started", "separation_completed"), listOf(started.getString("event"), completed.getString("event")))
        assertEquals(project.getJSONObject("job").getString("job_id"), completed.getString("job_id"))
        assertTrue(completed.isNull("ClientID"))
        assertEquals("opus", completed.getString("source_format"))
        assertEquals(48000, completed.getInt("sample_rate"))
        assertEquals(2.0, completed.getDouble("audio_seconds"))
        for (key in listOf("decode_seconds", "separate_seconds", "store_seconds", "total_seconds", "seconds_per_audio_second"))
            assertTrue(completed.getDouble(key) >= 0, key)
        assertEquals("completed", project.getJSONObject("job").getString("status"))
        assertEquals(1.0, project.getDouble("progress"))
        assertEquals(2.0, project.getDouble("audio_seconds"), 1e-4)
        val stems = (1 until 5).map { project.getJSONArray("assets").getJSONObject(it) }
        assertEquals(listOf("vocals", "drums", "bass", "other"), stems.map { it.getString("stem_name") })
        val files = stems.associate { it.getString("stem_name") to File(store.dir(id), "${it.getString("asset_id")}.wav") }
        // vocals, the loudest (4x), just below full scale; the others keep their balance to it
        assertEquals(0.999f, peak(files.getValue("vocals")), 2e-4f)
        assertEquals(0.999f / 4, peak(files.getValue("drums")), 2e-4f)
        assertEquals(0.999f * 3 / 4, peak(files.getValue("other")), 2e-4f)
        val start = project.getDouble("start_seconds")
        assertTrue(start in 0.45..0.49, "start $start")
        assertEquals(store.dir(id)!!.listFiles()!!.filter { it.extension != "json" }.sumOf { it.length() }, project.getLong("disk_bytes"))
        val vocals = stems[0].getString("asset_id")
        val peaks = JSONObject(File(store.dir(id), "$vocals.1024.json").readText())
        assertEquals(1024, peaks.getJSONArray("levels").length())
        assertEquals(88200 - (start * 44100).toInt(), peaks.getInt("frame_count"))
        assertEquals(8192, JSONObject(File(store.dir(id), "$vocals.8192.json").readText()).getJSONArray("levels").length())
        assertFalse(File(store.dir(id), "work").exists())
    }

    @Test
    fun `an external separation's level is divided back out as far as nothing clips, and its failure or a cancel ends the project`() {
        val id = queued()
        val quiet = Worker.Separate { _, work, progress ->
            progress(0.5)
            // the input at a quarter of its level: 0.1 comes back as 0.4; 0.3 would clip at 1.2, so the gain stops at 0.999
            listOf("vocals", "drums", "bass", "other").associateWith { name ->
                File(work, "$name.wav").also { f -> WavWriter(f).use { val v = FloatArray(4410) { if (name == "other") 0.3f else 0.1f }; it.write(v, v, v.size) } }
            } to 0.25f
        }
        assertTrue(Worker(store, decode, core, external = quiet).runNext())
        val project = store.read(id)!!
        assertEquals("completed", project.getJSONObject("job").getString("status"))
        val files = (1 until 5).associate { project.getJSONArray("assets").getJSONObject(it).let { a -> a.getString("stem_name") to File(store.dir(id), "${a.getString("asset_id")}.wav") } }
        assertEquals(0.999f, peak(files.getValue("other")), 2e-4f)
        assertEquals(0.333f, peak(files.getValue("vocals")), 2e-4f)

        val failing = queued()
        assertTrue(Worker(store, decode, core, external = { _, _, _ -> throw Worker.Failed("Audio could not be decoded for separation") }).runNext())
        assertEquals("Audio could not be decoded for separation", store.read(failing)!!.getJSONObject("job").getString("error_summary"))

        val cancelled = queued()
        assertTrue(Worker(store, decode, core, external = { _, _, progress -> store.update(cancelled) { it.put("cancel_requested", true) }; progress(0.1); error("not reached") }).runNext())
        assertEquals("cancelled", store.read(cancelled)!!.getJSONObject("job").getString("status"))
    }

    @Test
    fun `the stems are stored as FLAC, and one the encoder fails on stays WAV`() {
        val id = queued()
        val errors = mutableListOf<Throwable>()
        val calls = java.util.concurrent.atomic.AtomicInteger() // the stems are encoded at once, in any order
        val encode = { wav: File, flac: File -> if (calls.incrementAndGet() == 2) throw IOException("no encoder"); wav.copyTo(flac); Unit }
        Worker(store, decode, core, errors::add, EventLog(logFile), encode).runNext()
        val project = store.read(id)!!
        val stems = (1 until 5).map { project.getJSONArray("assets").getJSONObject(it) }
        assertEquals(listOf("flac", "flac", "flac", "wav"), stems.map { it.getString("media_format") }.sorted())
        for (stem in stems) {
            val file = store.asset(stem.getString("asset_id"))!!.second
            assertEquals(stem.getLong("byte_size"), file.length())
        }
        val dir = store.dir(id)!!
        assertEquals(listOf("flac", "flac", "flac", "opus", "wav"), dir.listFiles()!!.map { it.extension }.filter { it != "json" }.sorted())
        assertEquals("completed", project.getJSONObject("job").getString("status"))
        assertEquals(1, errors.size)
        assertEquals(listOf("separation_started", "flac_failed", "separation_completed"), events().map { it.getString("event") })
    }

    @Test
    fun `the peaks are those of the desktop's waveform_data`() {
        val file = File(root, "w.wav")
        val left = FloatArray(1000) { i -> (i % 37) / 40f * if (i % 2 == 0) 1 else -1 }
        WavWriter(file, pcm16 = true).use { it.write(left, FloatArray(1000), 1000) }
        val written = FloatArray(1000).also { WavSource(file).use { s -> s.read(0, 1000, it, FloatArray(1000), 0) } }
        for (points in listOf(7, 1000, 4096)) {
            val levels = Worker.waveform(file, "a", points, 0.01).getJSONArray("levels")
            val frames = 1000 - 441
            val buckets = minOf(points, frames)
            assertEquals(buckets, levels.length())
            for (b in 0 until buckets) {
                val expected = (441 + b * frames / buckets until 441 + (b + 1) * frames / buckets).maxOf { abs(written[it]) }
                assertEquals(expected.toDouble(), levels.getDouble(b), 1e-7, "points $points bucket $b")
            }
        }
    }

    @Test
    fun `a model that cannot be fetched or does not match fails the project with the desktop's messages`() {
        val model = { open: (String) -> java.io.InputStream -> ModelFile(File(root.parentFile, "m-${System.nanoTime()}.onnx"), "u", "0".repeat(64), 3, open) }
        val offline = queued()
        Worker(store, decode, core, log = EventLog(logFile), model = model { throw IOException("offline") }).runNext()
        assertEquals("Model weights could not be downloaded", store.read(offline)!!.getJSONObject("job").getString("error_summary"))
        val wrong = queued()
        Worker(store, decode, core, model = model { "abc".byteInputStream() }).runNext()
        assertEquals("Model weights failed the integrity check", store.read(wrong)!!.getJSONObject("job").getString("error_summary"))
        assertEquals("java.io.IOException", events().last().getString("error_type"))
    }

    @Test
    fun `the network is built once for the songs in the queue and closed when it is empty`() {
        queued(); queued()
        var built = 0
        var closed = 0
        val worker = Worker(store, decode, { built++; object : audiostems.engine.Core by core(), AutoCloseable { override fun close() { closed++ } } },
            log = EventLog(logFile))
        while (worker.runNext()) assertEquals(0, closed)
        assertEquals(1, built)
        assertEquals(1, closed)
        val (first, second) = events().filter { it.getString("event") == "separation_completed" }
        assertTrue(first.has("network_seconds"))
        assertFalse(second.has("network_seconds"))
    }

    @Test
    fun `the coarse peaks taken from the fine ones equal those read from the file`() {
        val file = File(root, "c.wav")
        val left = FloatArray(30011) { i -> ((i * 7919) % 1000) / 1000f * if (i % 3 == 0) 1 else -1 }
        WavWriter(file, pcm16 = true).use { it.write(left, FloatArray(30011), 30011) }
        val fine = Worker.waveform(file, "a", 8192, 0.013)
        assertEquals(Worker.waveform(file, "a", 1024, 0.013).toString(), Worker.coarser(fine, 1024).toString())
        val short = File(root, "s.wav").also { f -> WavWriter(f, pcm16 = true).use { it.write(left, left, 5000) } }
        assertEquals(null, Worker.coarser(Worker.waveform(short, "a", 8192, 0.0), 1024)) // 5000 levels: read again
    }

    @Test
    fun `a cancelled run keeps the source, a file that cannot be decoded fails, a stopped run starts again`() {
        val cancelled = queued()
        val worker = Worker(store, decode, { store.update(cancelled) { it.put("cancel_requested", true) }; core() })
        worker.runNext()
        store.read(cancelled)!!.let {
            assertEquals("cancelled", it.getJSONObject("job").getString("status"))
            assertEquals(1, it.getJSONArray("assets").length())
            assertFalse(it.has("cancel_requested"))
        }
        assertTrue(File(store.dir(cancelled), "source.opus").isFile)
        assertFalse(File(store.dir(cancelled), "work").exists())
        store.delete(cancelled)

        val broken = queued()
        val errors = mutableListOf<Throwable>()
        Worker(store, { _, _ -> throw IOException("not audio") }, core, errors::add, EventLog(logFile)).runNext()
        events().last().let {
            assertEquals("separation_failed", it.getString("event"))
            assertEquals("ERROR", it.getString("level"))
            assertEquals("java.io.IOException", it.getString("error_type"))
        }
        store.read(broken)!!.getJSONObject("job").let {
            assertEquals("failed", it.getString("status"))
            assertEquals("Audio could not be decoded for separation", it.getString("error_summary"))
        }
        assertEquals(1, errors.size)
        store.delete(broken)

        val stopped = queued()
        store.update(stopped) { it.getJSONObject("job").put("status", "separating") }
        Worker(store, decode, core).recover()
        assertEquals("queued", store.read(stopped)!!.getJSONObject("job").getString("status"))
        assertNull(store.read(stopped)!!.getJSONObject("job").opt("current_stage").takeIf { it != JSONObject.NULL })
    }

    @Test
    fun `a hot phone pauses the separation until it cools, and cancelling still works while it waits`() {
        val id = queued()
        var checks = 0
        val seen = mutableListOf<Boolean>()
        Worker(store, decode, core, log = EventLog(logFile), coolMillis = 1,
            hot = { (checks++ < 3).also { if (checks > 1) seen += store.read(id)!!.optBoolean("paused") } }).runNext()
        assertEquals(listOf(true, true, true), seen)
        val project = store.read(id)!!
        assertEquals("completed", project.getJSONObject("job").getString("status"))
        assertFalse(project.has("paused"))
        assertTrue(events().last().getDouble("paused_seconds") >= 0)
        assertTrue("separation_paused" in events().map { it.getString("event") })

        val other = queued()
        Worker(store, decode, core, coolMillis = 1, hot = { store.update(other) { it.put("cancel_requested", true) }; true }).runNext()
        assertEquals("cancelled", store.read(other)!!.getJSONObject("job").getString("status"))
    }

    @Test
    fun `YouTube songs are all downloaded before any is separated, a failure is tried again, then reported`() {
        val batch = "b"
        val search = store.createRemote("search_query", "Artist — Song", batch).getString("project_id")
        val link = store.createRemote("video_url", "https://youtu.be/abc", batch).getString("project_id")
        val local = queued() // a picked file waits too, but the downloads go first
        val order = mutableListOf<String>()
        var linkTries = 0
        val seen = mutableListOf<String>()
        val fetch = { project: JSONObject, folder: File, progress: (Double) -> Unit ->
            val id = project.getString("project_id")
            order += "download $id"
            if (id == link && ++linkTries < 3) throw IOException("reset")
            progress(0.5)
            seen += store.read(id)!!.getJSONObject("job").getString("status")
            Worker.Fetched(if (id == link) "abc" else "found", "Title $id", File(folder, "source.webm").apply { writeText("webm") })
        }
        val worker = Worker(store, { s, o -> order += "separate ${s.parentFile.name}"; decode(s, o) }, core, log = EventLog(logFile), fetch = fetch, retryDelays = listOf(1, 1))
        while (worker.runNext()) Unit
        assertEquals(listOf("download $search", "download $link", "download $link", "download $link"), order.take(4))
        assertEquals(listOf("separate $search", "separate $link", "separate $local"), order.drop(4))
        assertEquals(listOf("downloading", "downloading"), seen) // a search shows «searching» until its audio comes
        val done = store.read(search)!!
        assertEquals("completed", done.getJSONObject("job").getString("status"))
        assertEquals("Title $search", done.getString("title"))
        assertEquals("found", done.getString("source_id"))
        assertEquals("source_audio", done.getJSONArray("assets").getJSONObject(0).getString("asset_type"))
        assertEquals(listOf(1, 2), events().filter { it.getString("event") == "audio_download_failed" }.map { it.getInt("attempt") })

        val broken = store.createRemote("video_url", "https://youtu.be/gone", "c").getString("project_id")
        var tries = 0
        Worker(store, decode, core, fetch = { _, _, _ -> tries++; throw Worker.FetchFailed("Video has no audio-only stream", transient = false) }).runNext()
        assertEquals(1, tries) // not tried again
        assertEquals("Video has no audio-only stream", store.read(broken)!!.getJSONObject("job").getString("error_summary"))
        val flaky = store.createRemote("video_url", "https://youtu.be/flaky", "d").getString("project_id")
        Worker(store, decode, core, fetch = { _, _, _ -> throw IOException("reset") }, retryDelays = listOf(1, 1)).runNext()
        assertEquals("Video audio download failed", store.read(flaky)!!.getJSONObject("job").getString("error_summary"))
    }

    @Test
    fun `a download is cancelled at its next progress`() {
        val id = store.createRemote("video_url", "https://youtu.be/abc", "b").getString("project_id")
        Worker(store, decode, core, fetch = { _, folder, progress ->
            store.update(id) { it.put("cancel_requested", true) }
            progress(0.1)
            Worker.Fetched("abc", "T", File(folder, "source.webm"))
        }).runNext()
        assertEquals("cancelled", store.read(id)!!.getJSONObject("job").getString("status"))
    }
}
