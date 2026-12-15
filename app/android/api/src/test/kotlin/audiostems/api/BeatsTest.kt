package audiostems.api

import audiostems.engine.BeatThis
import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals

class BeatsTest {
    // A logit peak at each given time, 50 frames a second, as beat_this gives them
    private fun logits(times: List<Double>, frames: Int = 3000) = FloatArray(frames) { f ->
        val d = times.minOf { abs(f / 50.0 - it) }
        (8 * exp(-d * d / (2 * 0.02 * 0.02)) - 5).toFloat()
    }

    private fun result(times: List<Double>): org.json.JSONObject {
        val beat = logits(times)
        val track = Beats.track(beat, BeatThis.peaks(beat))
        return Beats.songResult(track, Beats.bars(track.beats, logits(times.filterIndexed { i, _ -> i % 4 == 1 })), 0.3)
    }

    private fun summary(r: org.json.JSONObject): List<Any> {
        val beats = r.getJSONArray("beats")
        val bars = r.getJSONArray("downbeats")
        return listOf(beats.length(), (0 until 3).map(beats::getDouble), beats.getDouble(beats.length() - 1), r.getJSONArray("tempo").toString(),
            r.getDouble("bpm"), r.getString("mode"), bars.length(), (0 until 2).map(bars::getDouble))
    }

    @Test
    fun `a steady song sits on one whole-BPM grid, as the desktop's beats module`() {
        assertEquals(listOf(123, listOf(0.398, 0.878, 1.358), 58.958, "[[0.398,125]]", 125.0, "steady", 31, listOf(0.878, 2.798)),
            summary(result(List(123) { 0.7 + 0.48 * it })))
    }

    @Test
    fun `a song that speeds up follows the band, as the desktop's beats module`() {
        val times = mutableListOf(0.7)
        while (times.last() < 59) times.add(times.last() + 0.5 * (1 - 0.0015 * (times.size - 1)))
        assertEquals(listOf(130, listOf(0.4, 0.9002, 1.3993), 58.702, "[[0.4,132.8]]", 132.8, "live", 33, listOf(0.9002, 2.8917)), summary(result(times)))
    }

    @Test
    fun `the beats route reads the source at 22_05 kHz, runs the model and keeps the result in song time`() {
        val store = ProjectStore(java.nio.file.Files.createTempDirectory("projects").toFile())
        val id = "00000000-0000-0000-0000-00000000000a"
        val dir = java.io.File(store.root, id).apply { mkdirs() }
        val silence = FloatArray(44100 * 60)
        audiostems.engine.WavWriter(java.io.File(dir, "source.wav")).use { it.write(silence, silence, silence.size) }
        val stem = "00000000-0000-0000-0000-0000000000a1"
        java.io.File(dir, "$stem.wav").writeBytes(java.io.File(dir, "source.wav").readBytes())
        java.io.File(dir, "project.json").writeText(org.json.JSONObject().put("project_id", id).put("title", "Song").put("name", org.json.JSONObject.NULL)
            .put("created_at", "2026-01-01T00:00:00Z").put("start_seconds", 0.3).put("source", "source.wav")
            .put("job", org.json.JSONObject().put("job_id", "job").put("status", "completed"))
            .put("assets", org.json.JSONArray().put(org.json.JSONObject().put("asset_id", stem).put("asset_type", "stem").put("stem_name", "drums").put("media_format", "wav"))).toString())
        val heard = mutableListOf<Int>()
        val times = List(123) { 0.7 + 0.48 * it }
        val api = LocalApi(store, analyses = Analyses(store, beatLogits = { signal, progress ->
            heard += signal.size
            progress(1.0)
            logits(times, signal.size / 441 + 1) to logits(times.filterIndexed { i, _ -> i % 4 == 1 }, signal.size / 441 + 1)
        }))
        fun state() = org.json.JSONObject(api.handle("GET", "/api/v1/projects/$id/beats").body.use { String(it.readBytes()) })
        assertEquals(202, api.handle("POST", "/api/v1/projects/$id/beats").status)
        var found = state()
        repeat(200) { if (found.getString("status") != "done") { Thread.sleep(50); found = state() } }
        assertEquals(listOf(22050 * 60), heard)
        assertEquals(listOf(123, listOf(0.398, 0.878, 1.358), 58.958, "[[0.398,125]]", 125.0, "steady", 31, listOf(0.878, 2.798)), summary(found.getJSONObject("result")))
        assertEquals(200, api.handle("POST", "/api/v1/projects/$id/beats").status)
        java.io.File(dir, "source.wav").delete()
        java.io.File(dir, "beats.json").delete()
        assertEquals(409, api.handle("POST", "/api/v1/projects/$id/beats").status) // no source: as the desktop
    }
}
