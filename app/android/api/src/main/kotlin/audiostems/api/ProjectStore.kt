package audiostems.api

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.util.UUID

/**
 * The projects on the phone, a folder each: `<root>/<project_id>/project.json` in the shape of the desktop's
 * GET /api/v1/projects/{id} plus the phone's own fields (batch_id, progress, audio_seconds, separation_started_at,
 * source), the source file `source.<ext>`, the stems `<asset_id>.flac` and their peaks `<asset_id>.<points>.json`.
 * The API and the separation service share it; every write replaces project.json whole, so a reader never sees half.
 */
class ProjectStore(val root: File) {
    init {
        root.mkdirs()
    }

    fun dir(id: String) = File(root, id).takeIf { UUID_TEXT.matches(id) }

    // under the writers' lock: on Windows a write replaces the file by delete and rename, and an open reader fails it
    fun read(id: String): JSONObject? = synchronized(this) { dir(id)?.resolve("project.json")?.takeIf { it.isFile }?.let { JSONObject(it.readText()) } }

    fun all(): List<JSONObject> {
        val found = root.listFiles { f -> File(f, "project.json").isFile }.orEmpty().mapNotNull { read(it.name) }
        val order = File(root, "order.json").takeIf { it.isFile }?.let { JSONArray(it.readText()) }
            ?.let { ids -> (0 until ids.length()).map(ids::getString) }.orEmpty()
        // as the desktop: the user's order first, the rest by creation
        return found.sortedWith(compareBy({ order.indexOf(it.getString("project_id")).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it.getString("created_at") }))
    }

    fun write(project: JSONObject) = synchronized(this) {
        val dir = dir(project.getString("project_id"))!!.apply { mkdirs() }
        val temporary = File(dir, "project.json.tmp")
        temporary.writeText(project.toString(1))
        check(temporary.renameTo(File(dir, "project.json")) || run { File(dir, "project.json").delete(); temporary.renameTo(File(dir, "project.json")) })
    }

    fun update(id: String, change: (JSONObject) -> Unit): JSONObject? = synchronized(this) { read(id)?.also { change(it); write(it) } }

    /** A queued project for the user's file `name`, its content copied from `content`. */
    fun create(name: String, content: InputStream): JSONObject {
        val id = UUID.randomUUID().toString()
        val extension = name.substringAfterLast('.', "").lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,5}")) } ?: "audio"
        val dir = File(root, id).apply { mkdirs() }
        // named by its content as on the desktop (the first 16 hex digits of its SHA-256), so a shared set finds it
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        java.security.DigestInputStream(content, digest).use { input -> File(dir, "source.$extension").outputStream().use { input.copyTo(it) } }
        val size = File(dir, "source.$extension").length()
        val value = "${digest.digest().joinToString("") { "%02x".format(it) }.take(16)}.$extension/$name"
        val project = JSONObject()
            .put("project_id", id).put("batch_id", UUID.randomUUID().toString())
            .put("input_type", "local_file").put("input_value", value).put("source_id", JSONObject.NULL)
            .put("title", name.substringBeforeLast('.').ifBlank { name }).put("name", JSONObject.NULL)
            .put("created_at", Instant.now().toString())
            .put("job", JSONObject().put("job_id", UUID.randomUUID().toString()).put("status", "queued")
                .put("current_stage", JSONObject.NULL).put("retry_count", 0).put("error_summary", JSONObject.NULL)
                .put("input_value", value)
                .put("separation_options", JSONObject().put("model_name", "htdemucs").put("device", "cpu")))
            .put("assets", JSONArray().put(JSONObject().put("asset_id", UUID.randomUUID().toString())
                .put("asset_type", "source_audio").put("stem_name", JSONObject.NULL).put("media_format", extension)
                .put("byte_size", size).put("available", true)))
            .put("start_seconds", 0.0).put("disk_bytes", size).put("shared_bytes", 0)
            .put("progress", 0.0).put("source", "source.$extension")
        write(project)
        return project
    }

    /** The project of an asset and the asset's file: a stem `<id>.flac`, or the source. */
    fun asset(assetId: String): Pair<JSONObject, File>? {
        if (!UUID_TEXT.matches(assetId)) return null
        for (project in all()) {
            val assets = project.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.getString("asset_id") != assetId) continue
                val dir = dir(project.getString("project_id"))!!
                // a linked project's files stay where the desktop's library keeps them (the native app's import)
                val file = asset.optString("path").takeIf { project.optBoolean("linked") && it.isNotEmpty() }?.let(::File)
                    ?: if (asset.getString("asset_type") == "source_audio") File(dir, project.getString("source"))
                    else File(dir, "$assetId.${asset.getString("media_format")}")
                return project to file
            }
        }
        return null
    }

    fun delete(id: String): Boolean = synchronized(this) {
        val dir = dir(id)?.takeIf { it.isDirectory } ?: return false
        dir.deleteRecursively()
    }

    fun order(ids: List<String>) {
        File(root, "order.json").writeText(JSONArray(ids).toString())
    }

    /** The next project with work for the service, in the user's order: first every song still to be downloaded (as
     *  the desktop's batches, no separation starts while a download waits), then a downloaded or queued one. */
    fun nextQueued(): JSONObject? {
        val waiting = all().filter { it.getJSONObject("job").getString("status") in setOf("queued", "downloaded") }
        return waiting.firstOrNull { !it.has("source") } ?: waiting.firstOrNull()
    }

    /** A queued project for a YouTube search or link (kind "search_query" or "video_url"): its audio comes later. */
    fun createRemote(kind: String, value: String, batch: String): JSONObject {
        val project = JSONObject()
            .put("project_id", UUID.randomUUID().toString()).put("batch_id", batch)
            .put("input_type", kind).put("input_value", value).put("source_id", JSONObject.NULL)
            .put("title", value).put("name", JSONObject.NULL).put("created_at", Instant.now().toString())
            .put("job", JSONObject().put("job_id", UUID.randomUUID().toString()).put("status", "queued")
                .put("current_stage", JSONObject.NULL).put("retry_count", 0).put("error_summary", JSONObject.NULL)
                .put("input_value", value)
                .put("separation_options", JSONObject().put("model_name", "htdemucs").put("device", "cpu")))
            .put("assets", JSONArray()).put("start_seconds", 0.0).put("disk_bytes", 0).put("shared_bytes", 0).put("progress", 0.0)
        write(project)
        return project
    }

    companion object {
        val UUID_TEXT = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
