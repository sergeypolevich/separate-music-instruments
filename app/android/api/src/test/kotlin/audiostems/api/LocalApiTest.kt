package audiostems.api

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class LocalApiTest {
    private val root = Files.createTempDirectory("projects").toFile()
    private val stem = "d14abeef-285c-4ac0-a104-3f90a66a0cb1"

    private fun project(id: String, created: String) = File(root, id).apply {
        mkdirs()
        File(this, "project.json").writeText(JSONObject()
            .put("project_id", id).put("input_type", "local_file").put("input_value", "0000000000000000.wav/Song.wav")
            .put("source_id", JSONObject.NULL).put("title", "Song $id").put("name", JSONObject.NULL).put("created_at", created)
            .put("job", JSONObject().put("job_id", "5c9455f0-c15d-4b24-a0d5-5d77d0c665c8").put("status", "completed"))
            .put("assets", JSONArray()).toString())
    }

    private fun text(answer: Answer) = answer.body.use { String(it.readBytes()) }

    @Test
    fun `projects are listed in the user's order, then by creation`() {
        val a = "00000000-0000-0000-0000-00000000000a"; val b = "00000000-0000-0000-0000-00000000000b"; val c = "00000000-0000-0000-0000-00000000000c"
        project(a, "2026-01-01T00:00:00+00:00"); project(b, "2026-01-02T00:00:00+00:00"); project(c, "2026-01-03T00:00:00+00:00")
        val api = LocalApi(root)
        val ids = { JSONArray(text(api.handle("GET", "/api/v1/projects"))).let { l -> (0 until l.length()).map { l.getJSONObject(it).getString("project_id") } } }
        assertEquals(listOf(a, b, c), ids())
        File(root, "order.json").writeText(JSONArray(listOf(c, a)).toString())
        assertEquals(listOf(c, a, b), ids())
        val first = JSONArray(text(api.handle("GET", "/api/v1/projects"))).getJSONObject(0)
        assertEquals("completed", first.getString("job_status"))
        assertEquals(1.0, first.getDouble("progress"))
        assertEquals("Song $c", JSONObject(text(api.handle("GET", "/api/v1/projects/$c"))).getString("title"))
        assertEquals(404, api.handle("GET", "/api/v1/projects/00000000-0000-0000-0000-000000000000").status)
        assertEquals(404, api.handle("GET", "/api/v1/projects/..").status)
    }

    @Test
    fun `a stem is served whole or by range, with its peaks`() {
        val dir = project("00000000-0000-0000-0000-00000000000a", "2026-01-01T00:00:00+00:00")
        File(dir, "$stem.flac").writeText("0123456789")
        File(dir, "$stem.1024.json").writeText("{\"levels\":[1]}")
        File(dir, "$stem.8192.json").writeText("{\"levels\":[8]}")
        val api = LocalApi(root)
        assertEquals("0123456789", text(api.handle("GET", "/api/v1/assets/$stem")))
        val part = api.handle("GET", "/api/v1/assets/$stem", headers = mapOf("Range" to "bytes=2-5"))
        assertEquals(206, part.status)
        assertEquals("bytes 2-5/10", part.headers["Content-Range"])
        assertEquals("2345", text(part))
        assertEquals("789", text(api.handle("GET", "/api/v1/assets/$stem", headers = mapOf("range" to "bytes=7-"))))
        assertEquals(416, api.handle("GET", "/api/v1/assets/$stem", headers = mapOf("Range" to "bytes=10-")).status)
        assertEquals("{\"levels\":[1]}", text(api.handle("GET", "/api/v1/assets/$stem/waveform")))
        assertEquals("{\"levels\":[8]}", text(api.handle("GET", "/api/v1/assets/$stem/waveform", mapOf("points" to "8192"))))
        assertEquals(422, api.handle("GET", "/api/v1/assets/$stem/waveform", mapOf("points" to "../x")).status)
        assertEquals(404, api.handle("GET", "/api/v1/assets/00000000-0000-0000-0000-000000000000").status)
        assertEquals(404, api.handle("DELETE", "/api/v1/projects/00000000-0000-0000-0000-00000000000a").status)
        // In the WebView the body starts at the file's start: the WebView skips to 2 itself, leaving 2345.
        val webView = LocalApi(root, skipsToRangeStart = true).handle("GET", "/api/v1/assets/$stem", headers = mapOf("Range" to "bytes=2-5"))
        assertEquals("bytes 2-5/10", webView.headers["Content-Range"])
        assertEquals("012345", text(webView))
    }
}
