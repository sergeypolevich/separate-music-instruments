package audiostems.desktop

import audiostems.api.ProjectStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The desktop's own library (~/Einspila: audio_stems.db, Music, Stems) in the native window until it moves to the
 *  native layout (version 41): `audio_stems.library` lists the separated projects read-only, and each becomes a
 *  `linked` project over its own files (nothing is copied; its waveforms go next to its project.json). Projects that
 *  left the library leave; the native window's own ones stay. */
object Library {
    private const val SCRIPT = "import sys; sys.path.insert(0, sys.argv[1]); from audio_stems.library import main; sys.exit(main(sys.argv[2:]))"

    /** config.data_home: ~/Einspila, or ~/Audio Stems while the launcher has not renamed it (creating ~/Einspila
     *  first would turn the desktop to an empty folder). */
    fun dataHome(user: File): File {
        val old = File(user, "Audio Stems")
        val new = File(user, "Einspila")
        return if (old.isDirectory && !new.exists()) old else new
    }

    fun import(store: ProjectStore, app: File, python: File = DesktopWorker.python(app)) {
        // waveforms kept from an earlier start are not computed again: a stem's file never changes under its id
        val have = File.createTempFile("einspila-waveforms", ".txt")
        try {
            have.writeText(store.root.listFiles().orEmpty().flatMap { dir -> dir.list().orEmpty().filter { it.endsWith(".8192.json") } }
                .map { it.removeSuffix(".8192.json") }.joinToString("\n"))
            val process = ProcessBuilder(python.path, "-I", "-c", SCRIPT, app.path, have.path).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val text = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "the library could not be read" }
            sync(store, JSONArray(text))
        } finally {
            have.delete()
        }
    }

    fun sync(store: ProjectStore, library: JSONArray) {
        val ids = mutableSetOf<String>()
        for (i in 0 until library.length()) {
            val p = library.getJSONObject(i)
            val id = p.getString("project_id")
            val dir = store.dir(id) ?: continue
            ids += id
            val assets = JSONArray()
            var bytes = 0L
            val from = p.getJSONArray("assets")
            for (k in 0 until from.length()) {
                val a = from.getJSONObject(k)
                a.optJSONObject("waveforms")?.let { w ->
                    dir.mkdirs()
                    for (points in w.keySet()) File(dir, "${a.getString("asset_id")}.$points.json").writeText(w.getJSONObject(points).toString())
                }
                a.remove("waveforms")
                bytes += a.optLong("byte_size")
                assets.put(a)
            }
            // Analyses reads <kind>.json: the desktop's finished beats (metronome, loops, count-in), chords, sections
            p.optJSONObject("analyses")?.let { found ->
                dir.mkdirs()
                for (kind in found.keySet()) File(dir, "$kind.json").writeText(JSONObject().put("status", "done").put("progress", 1.0)
                    .put("result", found.get(kind)).put("error", JSONObject.NULL).toString())
            }
            val job = JSONObject().put("job_id", p.getString("job_id")).put("status", "completed").put("current_stage", "separation")
                .put("retry_count", 0).put("error_summary", JSONObject.NULL).put("input_value", p.getString("input_value"))
                .put("separation_options", JSONObject().put("model_name", p.opt("model_name") ?: JSONObject.NULL))
            store.write(JSONObject().put("project_id", id).put("batch_id", p.getString("job_id")).put("linked", true)
                .put("input_type", p.getString("input_type")).put("input_value", p.getString("input_value"))
                .put("source_id", p.opt("source_id") ?: JSONObject.NULL).put("title", p.opt("title") ?: JSONObject.NULL)
                .put("name", p.opt("name") ?: JSONObject.NULL).put("created_at", p.getString("created_at"))
                .put("start_seconds", p.optDouble("start_seconds", 0.0)).put("assets", assets).put("job", job)
                .put("disk_bytes", bytes).put("progress", 1.0))
        }
        for (p in store.all()) if (p.optBoolean("linked") && p.getString("project_id") !in ids) store.delete(p.getString("project_id"))
    }
}
