package audiostems.api

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/** What the page gets back; [body] is read by the WebView and closed by it. */
class Answer(val status: Int, val mime: String, val body: InputStream, val headers: Map<String, String> = emptyMap())

/**
 * The part of the desktop's /api/v1 the page needs to show and play projects, over a folder of projects:
 * `<root>/<project_id>/project.json` holds what the desktop answers for GET /api/v1/projects/{id}, next to the stems
 * `<asset_id>.flac` and their peaks `<asset_id>.<points>.json` (tools/android_models/export_project.py writes them;
 * separation on the phone will too). `<root>/order.json` keeps the user's order of the projects.
 * Routes it does not know answer 404, as the desktop does for a missing project.
 * [skipsToRangeStart]: Android's WebView skips to a range's start in the body itself, so the body of a ranged answer
 * then begins at the file's start (and still ends at the range's end); the headers stay those of the range.
 */
class LocalApi(private val root: File, private val skipsToRangeStart: Boolean = false) {
    fun handle(method: String, path: String, query: Map<String, String> = emptyMap(), headers: Map<String, String> = emptyMap()): Answer {
        val parts = path.removePrefix("/api/v1/").split("/")
        return when {
            method == "GET" && path == "/api/v1/health" -> json(JSONObject().put("status", "ok").put("process", PROCESS))
            method == "GET" && path == "/api/v1/projects" -> json(JSONArray(projects().map(::listed)))
            method == "GET" && path == "/api/v1/queue" -> json(JSONArray())
            method == "GET" && path == "/api/v1/plugins" -> json(JSONArray()) // shortcut: no plugins until stage 3
            method == "GET" && path == "/api/v1/models" -> json(JSONArray().put(MODEL))
            method == "GET" && path == "/api/v1/storage" -> json(storage())
            method == "GET" && path == "/api/v1/reports/install" -> json(JSONObject().put("ask", false))
            method == "POST" && path == "/api/v1/client-log" -> Answer(204, "text/plain", ByteArray(0).inputStream())
            method == "GET" && parts.size == 2 && parts[0] == "projects" ->
                project(parts[1])?.let { json(JSONObject(it.readText())) } ?: missing("Project not found")
            method == "GET" && parts.size == 2 && parts[0] == "assets" -> stem(parts[1], headers["Range"] ?: headers["range"])
            method == "GET" && parts.size == 3 && parts[0] == "assets" && parts[2] == "waveform" -> {
                val points = query["points"] ?: "1024"
                if (points != "1024" && points != "8192") return error(422, "invalid_request", "Request data is invalid")
                val file = asset(parts[1])?.resolveSibling("${parts[1]}.$points.json")
                if (file != null && file.isFile) Answer(200, JSON, file.inputStream()) else missing("Asset not found")
            }
            else -> missing("Not found")
        }
    }

    private fun projects(): List<JSONObject> {
        val all = root.listFiles { f -> File(f, "project.json").isFile }.orEmpty()
            .map { JSONObject(File(it, "project.json").readText()) }
        val order = File(root, "order.json").takeIf { it.isFile }?.let { JSONArray(it.readText()) }
            ?.let { ids -> (0 until ids.length()).map(ids::getString) }.orEmpty()
        // as the desktop: the user's order first, the rest by creation
        return all.sortedWith(compareBy({ order.indexOf(it.getString("project_id")).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it.getString("created_at") }))
    }

    /** GET /api/v1/projects lists a project with these fields of its detail. */
    private fun listed(p: JSONObject): JSONObject {
        val job = p.getJSONObject("job")
        val done = job.getString("status") == "completed"
        return JSONObject().apply {
            for (key in listOf("project_id", "input_type", "input_value", "source_id", "title", "name", "created_at")) put(key, p.opt(key))
            put("job_id", job.getString("job_id"))
            put("job_status", job.getString("status"))
            put("progress", if (done) 1.0 else 0.0)
            put("eta_seconds", JSONObject.NULL)
        }
    }

    private fun storage() = JSONObject()
        .put("projects_bytes", root.walkTopDown().filter { it.isFile }.sumOf { it.length() })
        .put("unused_bytes", 0).put("temp_bytes", 0).put("models_bytes", 0).put("busy", false)

    private fun project(id: String) = File(root, id).takeIf { UUID.matches(id) }?.resolve("project.json")?.takeIf { it.isFile }

    private fun asset(id: String): File? = if (!UUID.matches(id)) null
    else root.listFiles().orEmpty().map { File(it, "$id.flac") }.firstOrNull { it.isFile }

    /** The stem, with HTTP ranges: the media element asks for parts. */
    private fun stem(id: String, range: String?): Answer {
        val file = asset(id) ?: return missing("Asset not found")
        val size = file.length()
        val asked = range?.let { RANGE.matchEntire(it.trim()) }
        val start = asked?.groupValues?.get(1)?.toLong() ?: 0L
        val end = minOf(asked?.groupValues?.get(2)?.toLongOrNull() ?: (size - 1), size - 1)
        if (asked != null && start >= size) return Answer(416, "text/plain", ByteArray(0).inputStream(), mapOf("Content-Range" to "bytes */$size"))
        val from = if (skipsToRangeStart) 0L else start
        val input = RandomAccessFile(file, "r").apply { seek(from) }
        val body = object : InputStream() {
            var left = end - from + 1
            override fun read(): Int = if (left <= 0) -1 else input.read().also { if (it >= 0) left-- }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                return input.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
            }
            override fun close() = input.close()
        }
        val headers = mutableMapOf("Accept-Ranges" to "bytes", "Content-Length" to "${end - start + 1}")
        if (asked != null) headers["Content-Range"] = "bytes $start-$end/$size"
        return Answer(if (asked != null) 206 else 200, "audio/flac", body, headers)
    }

    private fun json(value: Any) = Answer(200, JSON, value.toString().toByteArray().inputStream())

    private fun missing(message: String) = error(404, "not_found", message)

    private fun error(status: Int, code: String, message: String) = Answer(status, JSON,
        JSONObject().put("detail", JSONObject().put("code", code).put("message", message)).toString().toByteArray().inputStream())

    companion object {
        const val JSON = "application/json"
        private val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val RANGE = Regex("bytes=(\\d+)-(\\d*)")
        private val PROCESS = System.currentTimeMillis() // a new number tells the page the app has restarted
        private val MODEL = JSONObject().put("name", "htdemucs").put("label", "Demucs")
            .put("description", "Separation into four stems: guitar and keys go to Other.")
            .put("stems", JSONArray(listOf("vocals", "drums", "bass", "other")))
            .put("default", true).put("seconds_per_audio_second", 4.7).put("measured", false)
    }
}
