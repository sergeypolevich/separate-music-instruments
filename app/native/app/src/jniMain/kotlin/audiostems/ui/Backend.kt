package audiostems.ui

import audiostems.api.LocalApi
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.InputStream
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** The page's /api/v1 called in the process: the same routes, shapes and messages the page used (LocalApi).
 *  [api] makes the LocalApi around `picked`, which opens a file [upload] hands over by its name (as the phones'). */
class Backend(val prefs: Prefs, api: (picked: (String) -> InputStream?) -> LocalApi) {
    class Failed(val status: Int, message: String) : Exception(message)

    private val chosen = ConcurrentHashMap<String, File>()
    val api = api { name -> chosen.remove(name)?.inputStream() }

    /** The answer's JSON (an object or an array), or [Failed] with the server's message. */
    fun call(method: String, path: String, body: JSONObject? = null, query: Map<String, String> = emptyMap(), headers: Map<String, String> = emptyMap()): Any? {
        val headers = headers + body?.let { mapOf("X-Body" to URLEncoder.encode(it.toString(), "UTF-8")) }.orEmpty()
        val answer = api.handle(method, "/api/v1/$path", query, headers)
        val text = answer.body.use { it.readBytes().toString(Charsets.UTF_8) }
        val value = if (text.isBlank()) null else JSONTokener(text).nextValue()
        if (answer.status >= 400) throw Failed(answer.status, (value as? JSONObject)?.optJSONObject("error")?.optString("message") ?: "HTTP ${answer.status}")
        return value
    }

    fun projects(): List<JSONObject> = (call("GET", "projects") as JSONArray).let { a -> (0 until a.length()).map(a::getJSONObject) }
    fun project(id: String) = call("GET", "projects/$id") as JSONObject
    /** A new project from the user's file (POST uploads): the batch and job ids. */
    fun upload(file: File): JSONObject {
        chosen[file.name] = file  // shortcut: two files of one name uploaded at once share the slot; the page uploads them one by one too
        return call("POST", "uploads", headers = mapOf("X-Filename" to URLEncoder.encode(file.name, "UTF-8"))) as JSONObject
    }

    /** Songs by title or link, one project each (POST batches). */
    fun add(lines: List<String>) = call("POST", "batches", JSONObject().put("inputs", JSONArray(lines))) as JSONObject

    fun file(assetId: String): File? = api.store.asset(assetId)?.second

    /** The waveform's levels (0–1) of a stem, as the page draws them. */
    fun levels(assetId: String, points: Int = 1024): FloatArray? = runCatching {
        val levels = (call("GET", "assets/$assetId/waveform", query = mapOf("points" to "$points")) as JSONObject).getJSONArray("levels")
        FloatArray(levels.length()) { levels.getDouble(it).toFloat() }
    }.getOrNull()
}
