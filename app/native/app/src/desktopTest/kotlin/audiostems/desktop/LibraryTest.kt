package audiostems.desktop

import audiostems.api.LocalApi
import audiostems.api.ProjectStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryTest {
    private val store = ProjectStore(Files.createTempDirectory("einspila-native").toFile())
    private val music = Files.createTempDirectory("einspila-music").toFile()
    private val stem = File(music, "Stems/Song/vocals.flac").apply { parentFile.mkdirs(); writeText("fLaC") }
    private val id = "11111111-2222-3333-4444-555555555555"
    private val asset = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

    private fun library() = JSONArray().put(JSONObject().put("project_id", id).put("job_id", "99999999-2222-3333-4444-555555555555")
        .put("input_type", "search_query").put("input_value", "Song").put("source_id", JSONObject.NULL).put("title", "Song").put("name", "Mine")
        .put("created_at", "2027-01-02T00:00:00+00:00").put("start_seconds", 0.5).put("model_name", "hdemucs_mmi")
        .put("assets", JSONArray().put(JSONObject().put("asset_id", asset).put("asset_type", "stem").put("stem_name", "vocals")
            .put("media_format", "flac").put("byte_size", 4).put("path", stem.path).put("available", true)
            .put("waveforms", JSONObject().put("1024", JSONObject().put("levels", JSONArray(listOf(0.5))))))))

    @Test
    fun `a library project plays from its own file, stays unchanged here and leaves with the library`() {
        val own = store.create("Mine.wav", "RIFF".byteInputStream()).getString("project_id")
        Library.sync(store, library())
        assertEquals(stem, store.asset(asset)!!.second)
        val api = LocalApi(store)
        assertEquals(409, api.handle("DELETE", "/api/v1/projects/$id").status)
        assertEquals(200, api.handle("GET", "/api/v1/assets/$asset/waveform").status)
        assertEquals("Mine", JSONObject(api.handle("GET", "/api/v1/projects/$id").body.readBytes().decodeToString()).getString("name"))

        Library.sync(store, JSONArray())
        assertEquals(null, store.read(id))
        assertTrue(stem.isFile)  // the library's file is never touched
        assertTrue(store.read(own) != null)
    }

    @Test
    fun `the data home stays the old folder until the launcher renames it`() {
        val user = Files.createTempDirectory("einspila-user").toFile()
        assertEquals(File(user, "Einspila"), Library.dataHome(user))
        File(user, "Audio Stems").mkdir()
        assertEquals(File(user, "Audio Stems"), Library.dataHome(user))
        File(user, "Einspila").mkdir()
        assertEquals(File(user, "Einspila"), Library.dataHome(user))
    }
}
