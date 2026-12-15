package audiostems.api

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant

/** What the page gets back; [body] is read by the WebView and closed by it. */
class Answer(val status: Int, val mime: String, val body: InputStream, val headers: Map<String, String> = emptyMap())

/**
 * The part of the desktop's /api/v1 the page uses, over the phone's [ProjectStore]. Answers keep the desktop's
 * shapes, codes and messages (the page translates the messages). Routes it does not know answer 404.
 * - A request body comes URL-encoded in the X-Body header: Android's WebView does not hand bodies to the app
 *   (MainActivity's page wraps fetch to do that).
 * - An upload's file is not in the body either: [picked] opens the file the user chose under that name.
 * - [queued] is called when a project waits to be separated (the service starts).
 * - [share] hands a project's stems (each file with the name it is shared under) to the phone's «Share».
 * - [skipsToRangeStart]: Android's WebView skips to a range's start in the body itself, so the body of a ranged
 *   answer then begins at the file's start (and still ends at the range's end); the headers stay those of the range.
 */
class LocalApi(
    val store: ProjectStore,
    private val skipsToRangeStart: Boolean = false,
    private val picked: (String) -> InputStream? = { null },
    private val queued: () -> Unit = {},
    private val share: (List<Pair<File, String>>) -> Unit = {},
) {
    fun handle(method: String, path: String, query: Map<String, String> = emptyMap(), headers: Map<String, String> = emptyMap()): Answer {
        val parts = path.removePrefix("/api/v1/").split("/")
        val header = { name: String -> headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value }
        val body = { header("X-Body")?.let { JSONObject(URLDecoder.decode(it, "UTF-8")) } ?: JSONObject() }
        return when {
            method == "GET" && path == "/api/v1/health" -> json(JSONObject().put("status", "ok").put("process", PROCESS))
            method == "GET" && path == "/api/v1/projects" -> json(JSONArray(store.all().map(::listed)))
            method == "GET" && path == "/api/v1/queue" -> json(JSONArray(store.all().filter { active(it) }.map(::queueItem)))
            method == "GET" && path == "/api/v1/plugins" -> json(JSONArray()) // shortcut: no plugins until stage 3
            method == "GET" && path == "/api/v1/models" -> json(JSONArray().put(MODEL))
            method == "GET" && path == "/api/v1/storage" -> json(storage())
            method == "GET" && path == "/api/v1/reports/install" -> json(JSONObject().put("ask", false))
            method == "POST" && path == "/api/v1/client-log" -> empty()
            method == "POST" && path == "/api/v1/uploads" -> upload(header("X-Filename"))
            method == "PUT" && path == "/api/v1/projects/order" -> {
                val ids = body().optJSONArray("project_ids") ?: return invalid()
                store.order((0 until ids.length()).map(ids::getString))
                empty()
            }
            method == "GET" && parts.size == 2 && parts[0] == "batches" -> batch(parts[1])
            method == "POST" && parts.size == 3 && parts[0] == "jobs" && parts[2] == "cancel" -> cancel(parts[1])
            parts.size == 2 && parts[0] == "projects" -> project(method, parts[1], body)
            method == "POST" && parts.size == 3 && parts[0] == "projects" && parts[2] == "separate" -> separateAgain(parts[1])
            method == "POST" && parts.size == 3 && parts[0] == "projects" && parts[2] == "share" -> shareStems(parts[1])
            method == "GET" && parts.size == 2 && parts[0] == "assets" -> stem(parts[1], header("Range"))
            method == "GET" && parts.size == 3 && parts[0] == "assets" && parts[2] == "waveform" -> {
                val points = query["points"] ?: "1024"
                if (points != "1024" && points != "8192") return invalid()
                val file = store.asset(parts[1])?.second?.let { File(it.parentFile, "${parts[1]}.$points.json") }
                if (file != null && file.isFile) Answer(200, JSON, file.inputStream()) else missing("Asset not found")
            }
            else -> missing("Not found")
        }
    }

    private fun project(method: String, id: String, body: () -> JSONObject): Answer {
        val project = store.read(id) ?: return missing("Project not found")
        return when (method) {
            "GET" -> json(project)
            "PATCH" -> {
                val name = body().optString("name", "").trim()
                store.update(id) { it.put("name", name.ifEmpty { JSONObject.NULL }) }
                empty()
            }
            "DELETE" -> if (status(project) == "separating") error(409, "project_processing", "This project cannot be deleted while its batch is active")
                else { store.delete(id); empty() }
            else -> missing("Not found")
        }
    }

    /** «Separate»: a cancelled or failed project with its source goes back into the queue, in a batch of its own. */
    private fun separateAgain(id: String): Answer {
        val project = store.read(id) ?: return missing("Project not found")
        if (status(project) != "cancelled" && status(project) != "failed") return error(409, "not_separable", "Project is not stopped")
        if (!File(store.dir(id), project.optString("source", "-")).isFile) return error(409, "not_separable", "Project has no stored source audio")
        store.update(id) {
            it.getJSONObject("job").put("status", "queued").put("current_stage", JSONObject.NULL).put("error_summary", JSONObject.NULL)
            it.put("batch_id", java.util.UUID.randomUUID().toString()).put("progress", 0.0).remove("cancel_requested")
            it.remove("separation_started_at")
        }
        queued()
        return Answer(202, JSON, JSONObject().put("job_id", project.getJSONObject("job").getString("job_id")).toString().byteInputStream())
    }

    /** «Share stems» (the phone only): the stems as «<project> - <stem>.flac». */
    private fun shareStems(id: String): Answer {
        val project = store.read(id) ?: return missing("Project not found")
        val title = (if (project.isNull("name")) project.getString("title") else project.getString("name")).replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val assets = project.getJSONArray("assets")
        val stems = (0 until assets.length()).map(assets::getJSONObject).filter { it.getString("asset_type") == "stem" }
            .mapNotNull { a -> store.asset(a.getString("asset_id"))?.second?.takeIf { it.isFile }?.let { it to "$title - ${a.getString("stem_name")}.${it.extension}" } }
        if (stems.isEmpty()) return error(409, "no_stems", "The project has no stems yet")
        share(stems)
        return empty()
    }

    private fun upload(encoded: String?): Answer {
        val name = encoded?.let { URLDecoder.decode(it, "UTF-8") }?.substringAfterLast('/')?.substringAfterLast('\\')?.trim()
        if (name.isNullOrEmpty() || name.length > 255) return error(400, "missing_filename", "File name is required")
        val content = picked(name) ?: return error(400, "missing_filename", "File name is required")
        val project = store.create(name, content)
        val size = File(store.dir(project.getString("project_id")), project.getString("source")).length()
        if (size > UPLOAD_LIMIT_MB * 1024L * 1024L) {
            store.delete(project.getString("project_id"))
            return error(413, "file_too_large", "The file is larger than {limit} MB".replace("{limit}", "$UPLOAD_LIMIT_MB"))
        }
        queued()
        return Answer(202, JSON, JSONObject().put("batch_id", project.getString("batch_id"))
            .put("job_ids", JSONArray().put(project.getJSONObject("job").getString("job_id"))).toString().byteInputStream())
    }

    private fun batch(id: String): Answer {
        val project = store.all().firstOrNull { it.optString("batch_id") == id } ?: return missing("Batch not found")
        val job = project.getJSONObject("job")
        val state = when (val s = job.getString("status")) { "queued" -> "queued"; "separating" -> "processing"; else -> s }
        return json(JSONObject().put("batch_id", id).put("status", state).put("result_summary", JSONObject.NULL)
            .put("created_at", project.getString("created_at")).put("jobs", JSONArray().put(job)))
    }

    /** Not started: the project goes; separating: the service stops it at its next chunk and keeps the source. */
    private fun cancel(jobId: String): Answer {
        val project = store.all().firstOrNull { it.getJSONObject("job").getString("job_id") == jobId } ?: return missing("Job not found")
        val id = project.getString("project_id")
        return when (status(project)) {
            "queued" -> { store.delete(id); json(JSONObject().put("state", "deleted")) }
            "separating" -> { store.update(id) { it.put("cancel_requested", true) }; json(JSONObject().put("state", "cancelling")) }
            else -> error(409, "job_finished", "The job has already finished")
        }
    }

    /** GET /api/v1/projects lists a project with these fields of its detail. */
    private fun listed(p: JSONObject): JSONObject {
        val job = p.getJSONObject("job")
        return JSONObject().apply {
            for (key in listOf("project_id", "input_type", "input_value", "source_id", "title", "name", "created_at")) put(key, p.opt(key))
            put("job_id", job.getString("job_id"))
            put("job_status", job.getString("status"))
            put("progress", if (job.getString("status") == "completed") 1.0 else p.optDouble("progress", 0.0))
            put("eta_seconds", eta(p) ?: JSONObject.NULL)
        }
    }

    private fun queueItem(p: JSONObject) = JSONObject().put("kind", "job").put("job_id", p.getJSONObject("job").getString("job_id"))
        .put("project_id", p.getString("project_id")).put("title", p.optString("name").ifEmpty { p.getString("title") })
        .put("status", status(p)).put("progress", p.optDouble("progress", 0.0)).put("eta_seconds", eta(p) ?: JSONObject.NULL)

    /** As the desktop: the usual length before separation, then what the progress says is left. */
    private fun eta(p: JSONObject): Long? {
        val seconds = p.optDouble("audio_seconds", 0.0).takeIf { it > 0 && active(p) } ?: return null
        val expected = seconds * SECONDS_PER_AUDIO_SECOND
        val started = p.optString("separation_started_at").takeIf { it.isNotEmpty() } ?: return expected.toLong()
        val elapsed = Duration.between(Instant.parse(started), Instant.now()).toMillis() / 1000.0
        val done = p.optDouble("progress", 0.0)
        return maxOf(0.0, if (done >= 0.05) elapsed / done - elapsed else expected - elapsed).toLong()
    }

    private fun status(p: JSONObject) = p.getJSONObject("job").getString("status")
    private fun active(p: JSONObject) = status(p) == "queued" || status(p) == "separating"

    private fun storage() = JSONObject()
        .put("projects_bytes", store.root.walkTopDown().filter { it.isFile }.sumOf { it.length() })
        .put("unused_bytes", 0).put("temp_bytes", 0).put("models_bytes", 0).put("busy", store.all().any { active(it) })

    /** The stem or source file, with HTTP ranges: the media element asks for parts. */
    private fun stem(id: String, range: String?): Answer {
        val file = store.asset(id)?.second?.takeIf { it.isFile } ?: return missing("Asset not found")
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
        val type = TYPES[file.extension.lowercase()] ?: "application/octet-stream"
        return Answer(if (asked != null) 206 else 200, type, body, headers)
    }

    private fun json(value: Any) = Answer(200, JSON, value.toString().byteInputStream())
    private fun empty() = Answer(204, "text/plain", ByteArray(0).inputStream())
    private fun missing(message: String) = error(404, "not_found", message)
    private fun invalid() = error(422, "invalid_request", "Request data is invalid")

    private fun error(status: Int, code: String, message: String) = Answer(status, JSON,
        JSONObject().put("detail", JSONObject().put("code", code).put("message", message)).toString().byteInputStream())

    companion object {
        const val JSON = "application/json"
        const val UPLOAD_LIMIT_MB = 500
        const val SECONDS_PER_AUDIO_SECOND = 4.7 // measured on the POCO C81 Pro, the floor phone
        private val RANGE = Regex("bytes=(\\d+)-(\\d*)")
        private val PROCESS = System.currentTimeMillis() // a new number tells the page the app has restarted
        private val TYPES = mapOf("flac" to "audio/flac", "wav" to "audio/wav", "mp3" to "audio/mpeg", "m4a" to "audio/mp4",
            "mp4" to "video/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg", "opus" to "audio/ogg", "webm" to "audio/webm")
        private val MODEL = JSONObject().put("name", "htdemucs").put("label", "Demucs")
            .put("description", "Separation into four stems: guitar and keys go to Other.")
            .put("stems", JSONArray(listOf("vocals", "drums", "bass", "other")))
            .put("default", true).put("seconds_per_audio_second", SECONDS_PER_AUDIO_SECOND).put("measured", false)
    }
}

/** The next file the user picked under one name; the last one stays, so a retried upload of it still finds it. */
fun <T> next(waiting: java.util.Queue<T>): T? = if (waiting.size > 1) waiting.poll() else waiting.peek()
