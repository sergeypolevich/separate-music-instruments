package audiostems.api

import audiostems.engine.WavWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChordsTest {
    // C, A minor and G major triads, 4 s each, then 2 s of silence: chords.py's answers for this signal.
    private fun song(rate: Int) = FloatArray(14 * rate) { i ->
        val notes = when (i / (4 * rate)) { 0 -> listOf(261.63, 329.63, 392.0); 1 -> listOf(220.0, 261.63, 329.63); 2 -> listOf(196.0, 246.94, 293.66); else -> emptyList() }
        (notes.sumOf { sin(2 * PI * it * i / rate) } / 3).toFloat()
    }

    @Test
    fun `chords match the desktop's, per half second and on the beats, at both rates`() {
        for (rate in listOf(22050, 44100)) {
            assertEquals(listOf(Triple(0.0, 4.0, "C"), Triple(4.0, 8.0, "Am"), Triple(8.0, 12.5, "G")), Chords.detect(song(rate), rate = rate))
            assertEquals(listOf(Triple(0.0, 4.25, "C"), Triple(4.25, 8.25, "Am"), Triple(8.25, 14.0, "G")),
                Chords.detect(song(rate), List(24) { it * 0.5 + 0.25 }, rate))
        }
    }

    @Test
    fun `low chords are told apart, as on the desktop`() {
        val low = listOf(listOf(37, 40, 44), listOf(40, 44, 47), listOf(42, 45, 49), listOf(34, 37, 41), listOf(32, 36, 39), listOf(41, 44, 48))
        val names = listOf("C#m", "E", "F#m", "Bbm", "Ab", "Fm")
        for (rate in listOf(22050, 44100)) {
            val signal = FloatArray(12 * rate) { i -> low[i / (2 * rate)].sumOf { sin(2 * PI * 440 * Math.pow(2.0, (it - 69) / 12.0) * (i % (2 * rate)) / rate) }.toFloat() }
            assertEquals(names.mapIndexed { k, name -> Triple(2.0 * k, 2.0 * k + 2, name) }, Chords.detect(signal, rate = rate))
        }
    }

    @Test
    fun `the chords route analyses the stems without vocals and drums, in song time, once`() {
        val store = ProjectStore(Files.createTempDirectory("projects").toFile())
        val id = "00000000-0000-0000-0000-00000000000a"
        val dir = File(store.root, id).apply { mkdirs() }
        val assets = JSONArray()
        for ((name, asset) in listOf("other" to "00000000-0000-0000-0000-0000000000a1", "vocals" to "00000000-0000-0000-0000-0000000000a2")) {
            val samples = if (name == "other") song(44100) else FloatArray(14 * 44100) { sin(2 * PI * 466.16 * it / 44100).toFloat() }
            WavWriter(File(dir, "$asset.wav")).use { it.write(samples, samples, samples.size) }
            assets.put(JSONObject().put("asset_id", asset).put("asset_type", "stem").put("stem_name", name).put("media_format", "wav"))
        }
        File(dir, "project.json").writeText(JSONObject().put("project_id", id).put("title", "Song").put("name", JSONObject.NULL)
            .put("created_at", "2026-01-01T00:00:00Z").put("start_seconds", 1.0)
            .put("job", JSONObject().put("job_id", "job").put("status", "completed")).put("assets", assets).toString())
        val api = LocalApi(store, analyses = Analyses(store))
        fun state(answer: Answer) = JSONObject(answer.body.use { String(it.readBytes()) })
        assertEquals("none", state(api.handle("GET", "/api/v1/projects/$id/chords")).getString("status"))
        assertEquals(202, api.handle("POST", "/api/v1/projects/$id/chords").status)
        var found = state(api.handle("GET", "/api/v1/projects/$id/chords"))
        repeat(200) { if (found.getString("status") != "done") { Thread.sleep(50); found = state(api.handle("GET", "/api/v1/projects/$id/chords")) } }
        val chords = found.getJSONObject("result").getJSONArray("chords")
        assertEquals(listOf("C" to 0.0, "Am" to 3.0, "G" to 7.0), (0 until chords.length()).map { chords.getJSONObject(it).let { c -> c.getString("chord") to c.getDouble("start") } })
        assertEquals(200, api.handle("POST", "/api/v1/projects/$id/chords").status) // done: not analysed again
        assertEquals(false, state(api.handle("GET", "/api/v1/projects/$id/chords")).getBoolean("outdated"))
        // found by an older algorithm: they stay, marked as outdated, until asked for again
        File(dir, "chords.json").let { it.writeText(it.readText().replace("\"algorithm\":${Chords.ALGORITHM}", "\"algorithm\":1")) }
        assertEquals(true, state(api.handle("GET", "/api/v1/projects/$id/chords")).getBoolean("outdated"))
        assertEquals(202, api.handle("POST", "/api/v1/projects/$id/chords").status)
        assertEquals(404, api.handle("GET", "/api/v1/projects/00000000-0000-0000-0000-00000000000b/chords").status)
    }

    @Test
    fun `stems decode in parallel and their decoded copies are deleted when one fails`() {
        val dir = Files.createTempDirectory("stems").toFile()
        val stems = listOf("a", "b").map { name -> File(dir, "$name.wav").also { f -> song(44100).let { WavWriter(f).use { w -> w.write(it, it, it.size) } } } }
        val copies = Files.createTempDirectory("copies").toFile()
        val analyses = Analyses(ProjectStore(dir), decoded = { stem ->
            if (stem.name == "b.wav") throw java.io.IOException("cannot decode")
            stem.copyTo(File(copies, stem.name))
        })
        assertFailsWith<Exception> { analyses.chords(stems, 0.0, emptyList()) {} }
        assertEquals(emptyList(), copies.list()!!.toList())
        assertEquals(listOf("C", "Am", "G"), analyses.chords(stems.take(1), 0.0, emptyList()) {}.getJSONArray("chords").let { c -> (0 until c.length()).map { c.getJSONObject(it).getString("chord") } })
        assertEquals(emptyList(), copies.list()!!.toList())
    }
}
