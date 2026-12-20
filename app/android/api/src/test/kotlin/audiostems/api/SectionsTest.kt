package audiostems.api

import audiostems.engine.AllInOne
import audiostems.engine.WavWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class SectionsTest {
    @Test
    fun `the sections route reads all the stems, runs the models and keeps the sections in song time`() {
        val store = ProjectStore(java.nio.file.Files.createTempDirectory("projects").toFile())
        val id = "00000000-0000-0000-0000-00000000000b"
        val dir = File(store.root, id).apply { mkdirs() }
        val silence = FloatArray(44100 * 10)
        val assets = JSONArray()
        for ((i, name) in listOf("bass", "drums", "guitar", "other", "vocals").withIndex()) {
            val asset = "00000000-0000-0000-0000-0000000000b$i"
            WavWriter(File(dir, "$asset.wav")).use { it.write(silence, silence, silence.size) }
            assets.put(JSONObject().put("asset_id", asset).put("asset_type", "stem").put("stem_name", name).put("media_format", "wav"))
        }
        File(dir, "project.json").writeText(JSONObject().put("project_id", id).put("title", "Song").put("name", JSONObject.NULL)
            .put("created_at", "2026-01-01T00:00:00Z").put("start_seconds", 0.3).put("source", "source.wav")
            .put("job", JSONObject().put("job_id", "job").put("status", "completed")).put("assets", assets).toString())
        val heard = mutableListOf<Int>()
        // one boundary at 5 s: a verse, then a chorus
        val api = LocalApi(store, analyses = Analyses(store, sectionLogits = { spect, frames, progress ->
            heard += listOf(spect.size, frames)
            progress(1.0)
            FloatArray(frames * 13) { k -> val t = k / 13; when (k % 13) { 2 -> if (t == 500) 10f else -10f; 11 -> if (t < 500) 5f else 0f; 12 -> if (t >= 500) 5f else 0f; else -> 0f } }
        }))
        fun state() = JSONObject(api.handle("GET", "/api/v1/projects/$id/sections").body.use { String(it.readBytes()) })
        assertEquals(202, api.handle("POST", "/api/v1/projects/$id/sections").status)
        var found = state()
        repeat(200) { if (found.getString("status") != "done") { Thread.sleep(50); found = state() } }
        assertEquals(listOf(4 * 1000 * AllInOne.BANDS, 1000), heard)
        val result = found.getJSONObject("result")
        val parts = result.getJSONArray("sections").let { a -> (0 until a.length()).map { a.getJSONObject(it).let { p -> Triple(p.getDouble("start"), p.getDouble("end"), p.getString("label")) } } }
        assertEquals(listOf(Triple(0.0, 4.7, "verse"), Triple(4.7, 9.7, "chorus")) to "all-in-one-2", parts to result.getString("algorithm"))
        assertEquals(false, found.getBoolean("outdated"))
        assertEquals(200, api.handle("POST", "/api/v1/projects/$id/sections").status)

        File(dir, "sections.json").delete()
        File(dir, "00000000-0000-0000-0000-0000000000b4.wav").delete()
        assertEquals(409, api.handle("POST", "/api/v1/projects/$id/sections").status) // no vocals: as the desktop
    }
}
