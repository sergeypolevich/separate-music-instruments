package audiostems.api

import audiostems.engine.AllInOne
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
 * - [share] hands files (each with the name it is shared under) to the phone's «Share»: a set of songs.
 * - A binary body (the page's rendered WAV) comes as a file the page wrote through the app: [bodies] finds it by
 *   the X-Body-File header. [exported] tells whether an export of that name exists, [saveExport] keeps one as FLAC.
 * - [catalog]: the manifests of the plugins the phone offers (web/plugins/<id>/manifest.json), in the store's order.
 * - [sources] reads a typed line as the desktop's source adapter (kind and value; it throws with the desktop's
 *   message for a link it does not take); without it (a build for the store) there are no YouTube batches.
 * - [analyses] finds a project's beats, chords and sections in the background, as the desktop's analysis process.
 * - [temp] is the app's cache (request bodies, decoded copies), cleaned with the storage; [models] the size of the
 *   downloaded separation weights.
 * - [sendReport] posts a report the user chose to send (the desktop's receiver); it throws when not accepted.
 * - [releases] reads the GitHub release list (the desktop's updates._RELEASES_URL) when the user checks for updates.
 * - [platform] is what a report says; [exportFolder] where [saveExport] keeps the files, as the page shows it.
 * - [memory]: the phone's total memory in bytes, which decides whether «Improve quality» can run here.
 * - [skipsToRangeStart]: Android's WebView skips to a range's start in the body itself, so the body of a ranged
 *   answer then begins at the file's start (and still ends at the range's end); the headers stay those of the range.
 */
class LocalApi(
    val store: ProjectStore,
    private val skipsToRangeStart: Boolean = false,
    private val picked: (String) -> InputStream? = { null },
    private val queued: () -> Unit = {},
    private val share: (List<Pair<File, String>>) -> Unit = {},
    private val bodies: (String) -> File? = { null },
    private val exported: (String) -> Boolean = { false },
    private val saveExport: (wav: File, rate: Int, name: String) -> Unit = { _, _, _ -> },
    private val sources: ((String) -> Pair<String, String>)? = null,
    private val catalog: () -> List<JSONObject> = { emptyList() },
    private val analyses: Analyses? = null,
    private val temp: File? = null,
    private val models: () -> Long = { 0L },
    private val version: String = "1",
    private val sendReport: (JSONObject) -> Unit = { throw java.io.IOException("no receiver") },
    private val releases: () -> String = { throw java.io.IOException("no release list") },
    private val memory: () -> Long = { Long.MAX_VALUE },
    private val platform: String = "android",
    private val exportFolder: String = "Music/Einspila", // Exports.FOLDER
) {
    fun handle(method: String, path: String, query: Map<String, String> = emptyMap(), headers: Map<String, String> = emptyMap()): Answer {
        val parts = path.removePrefix("/api/v1/").split("/")
        val header = { name: String -> headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value }
        // a long text body comes as a file, as binary ones do (a header has no room for it)
        val body = { (header("X-Body")?.let { URLDecoder.decode(it, "UTF-8") }
            ?: header("X-Body-File")?.let(bodies)?.let { f -> f.readText().also { f.delete() } })?.let(::JSONObject) ?: JSONObject() }
        return when {
            method == "GET" && path == "/api/v1/health" -> json(JSONObject().put("status", "ok").put("process", PROCESS).put("search", sources != null).put("version", version))
            method == "GET" && path == "/api/v1/projects" -> json(JSONArray(store.all().map(::listed)))
            method == "GET" && path == "/api/v1/queue" -> json(JSONArray(store.all().filter { active(it) }.map(::queueItem)
                + store.all().filter { upgrading(it) }.map(::upgradeItem)))
            method == "GET" && path == "/api/v1/plugins" -> json(JSONArray(catalog().map { plugin(it) }))
            parts[0] == "plugins" && parts.size in 2..3 -> pluginRoute(method, parts, body)
            parts.size == 4 && parts[0] == "projects" && parts[2] == "plugins" -> pluginData(method, parts[1], parts[3], body)
            parts.size in 5..6 && parts[0] == "projects" && parts[2] == "plugins" && parts[4] == "files" ->
                header("X-Body-File")?.let(bodies).let { file -> try { pluginFiles(method, parts[1], parts[3], parts.getOrNull(5), file) } finally { file?.delete() } }
            method == "GET" && path == "/api/v1/models" -> json(JSONArray().put(MODEL))
            method == "GET" && path == "/api/v1/storage" -> json(storage())
            method == "POST" && path == "/api/v1/storage/cleanup" -> when {
                !body().optBoolean("confirmed") -> error(409, "confirmation_required", "Confirm the cleanup first")
                busy() -> error(409, "processing_active", "Wait until the separation ends, then clean up")
                // shortcut: checked once, not locked, as the desktop's; a request body written meanwhile could go
                else -> leftovers().let { (unused, temporary) -> json(JSONObject().put("freed_bytes", (unused + temporary).sumOf { bytes(it) - bytes(it.also { f -> f.deleteRecursively() }) })) }
            }
            method == "GET" && path == "/api/v1/reports/install" -> json(JSONObject().put("ask", !answers().has("install_ok")).put("report", report("install_ok")))
            method == "GET" && parts.size == 3 && parts[0] == "projects" && parts[2] == "report" -> store.read(parts[1])
                ?.let { errorReport(it) ?: error(409, "not_failed", "This project has not failed") } ?: missing("Project not found")
            method == "POST" && path == "/api/v1/reports" -> postReport(body())
            method == "GET" && path == "/api/v1/updates" -> updates()
            method == "POST" && path == "/api/v1/client-log" -> empty()
            method == "POST" && path == "/api/v1/uploads" -> upload(header("X-Filename"))
            method == "PUT" && path == "/api/v1/projects/order" -> {
                val ids = body().optJSONArray("project_ids") ?: return invalid()
                store.order((0 until ids.length()).map(ids::getString))
                empty()
            }
            parts[0] == "sets" && parts.size <= 3 -> sets(method, parts, body)
            path == "/api/v1/practice" -> practice(method, body)
            method == "GET" && parts.size == 2 && parts[0] == "batches" -> batch(parts[1])
            method == "POST" && path == "/api/v1/batches" && sources != null -> createBatch(body(), sources)
            method == "POST" && parts.size == 3 && parts[0] == "jobs" && parts[2] == "cancel" -> cancel(parts[1])
            parts.size == 2 && parts[0] == "projects" -> project(method, parts[1], body)
            parts.size == 3 && parts[0] == "projects" && parts[2] in setOf("separate", "upgrade") && method != "GET" && store.read(parts[1])?.optBoolean("linked") == true -> linked()
            method == "POST" && parts.size == 3 && parts[0] == "projects" && parts[2] == "separate" -> separateAgain(parts[1])
            method == "POST" && parts.size == 3 && parts[0] == "projects" && parts[2] == "exports" ->
                header("X-Body-File")?.let(bodies).let { body -> try { export(parts[1], query, body) } finally { body?.delete() } }
            parts.size == 3 && parts[0] == "projects" && parts[2] in setOf("beats", "chords", "sections") && analyses != null -> analysis(method, parts[1], parts[2], analyses)
            parts.size == 3 && parts[0] == "projects" && parts[2] == "upgrade" -> upgrade(method, parts[1])
            method == "GET" && parts.size == 2 && parts[0] == "assets" -> stem(parts[1], header("Range"))
            method == "GET" && parts.size == 3 && parts[0] == "assets" && parts[2] == "waveform" -> {
                val points = query["points"] ?: "1024"
                if (points != "1024" && points != "8192") return invalid()
                // next to the project's project.json (a linked project's stem lives elsewhere)
                val file = store.asset(parts[1])?.first?.let { store.dir(it.getString("project_id")) }?.let { File(it, "${parts[1]}.$points.json") }
                if (file != null && file.isFile) Answer(200, JSON, file.inputStream()) else missing("Asset not found")
            }
            else -> missing("Not found")
        }
    }

    /** Sets of songs, as the desktop's /api/v1/sets: `sets.json` in the store's root, a list of {set_id, name,
     *  project_ids}. A deleted project is dropped from the sets when they are next read. */
    private fun sets(method: String, parts: List<String>, body: () -> JSONObject): Answer = synchronized(store) {
        val file = File(store.root, "sets.json")
        val known = store.all().map { it.getString("project_id") }.toSet()
        val ids = { array: JSONArray -> (0 until array.length()).map(array::getString) }
        val sets = file.takeIf { it.isFile }?.let { JSONArray(it.readText()) }?.let { all -> (0 until all.length()).map(all::getJSONObject) }
            .orEmpty().onEach { it.put("project_ids", JSONArray(ids(it.getJSONArray("project_ids")).filter { id -> id in known })) }
        val save = { list: List<JSONObject> ->
            val temporary = File(store.root, "sets.json.tmp").apply { writeText(JSONArray(list).toString()) }
            check(temporary.renameTo(file) || run { file.delete(); temporary.renameTo(file) })
        }
        val name = { body().optString("name", "").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").takeIf { it.isNotEmpty() && it.length <= 200 } }
        if (parts.size == 1) return when (method) {
            "GET" -> json(JSONArray(sets))
            "POST" -> name()?.let { JSONObject().put("set_id", java.util.UUID.randomUUID().toString()).put("name", it).put("project_ids", JSONArray()) }
                ?.let { set -> save(sets + set); json(set) } ?: invalid()
            else -> missing("Not found")
        }
        val set = sets.firstOrNull { it.getString("set_id") == parts[1] } ?: return missing("Set not found")
        when {
            parts.size == 2 && method == "PATCH" -> name()?.let { set.put("name", it); save(sets); empty() } ?: invalid()
            parts.size == 2 && method == "DELETE" -> { save(sets - set); empty() }
            // the set to send on (the page wrote it; no audio): the phone's «Share» with <set name>.audiostems
            parts.size == 3 && parts[2] == "file" && method == "POST" -> {
                val content = body().takeIf { it.optString("format") == "audiostems-set" } ?: return invalid()
                val name = "${safeName(set.getString("name"))}.audiostems"
                share(listOf(File(temp ?: store.root, "set.audiostems").apply { writeText(content.toString(1)) } to name))
                json(JSONObject().put("name", name).put("shared", true))
            }
            parts.size == 3 && parts[2] == "songs" && method == "PUT" -> {
                val songs = body().optJSONArray("project_ids")?.let(ids) ?: return invalid()
                if (songs.toSet().size != songs.size || !known.containsAll(songs)) return error(409, "conflict", "The project list has changed")
                set.put("project_ids", JSONArray(songs)); save(sets); empty()
            }
            else -> missing("Not found")
        }
    }

    private fun project(method: String, id: String, body: () -> JSONObject): Answer {
        val project = store.read(id) ?: return missing("Project not found")
        if (method != "GET" && project.optBoolean("linked")) return linked()
        return when (method) {
            "GET" -> json(project.put("upgrade", upgradeState(project)))
            "PATCH" -> {
                val name = body().optString("name", "").trim()
                store.update(id) { it.put("name", name.ifEmpty { JSONObject.NULL }) }
                empty()
            }
            "DELETE" -> if (status(project) in setOf("searching", "downloading", "separating")) error(409, "project_processing", "This project cannot be deleted while its batch is active")
                else { store.delete(id); empty() }
            else -> missing("Not found")
        }
    }

    /** A project of the desktop's library shown over its own files (the native app, docs/NATIVE.md): it changes
     *  there until the library moves to the native layout. */
    private fun linked() = error(409, "project_linked", "This project is in the browser version's library: change it there until the move")

    // «Improve quality» (the desktop's upgrade): the song separated again by BS-RoFormer SW into six stems, the job
    // in the project's `upgrade_job` (status queued, running, done or failed; progress, error, started_at).
    private fun upgradeState(p: JSONObject): JSONObject {
        val job = p.optJSONObject("upgrade_job") ?: JSONObject()
        val status = job.optString("status", "none")
        val best = p.getJSONObject("job").optJSONObject("separation_options")?.optString("model_name") == UPGRADE_MODEL
        val seconds = p.optDouble("audio_seconds", 0.0)
        val estimate = if (seconds > 0 && gigabytes(memory()) >= UPGRADE_MEMORY_GB) Math.round(seconds * UPGRADE_SECONDS_PER_AUDIO_SECOND) else null
        val done = job.optDouble("progress", 0.0)
        val started = job.optString("started_at")
        val eta = when {
            status == "queued" -> estimate
            status == "running" && estimate != null && started.isNotEmpty() -> {
                val elapsed = Duration.between(Instant.parse(started), Instant.now()).toMillis() / 1000.0
                Math.round(maxOf(0.0, if (done >= 0.05) elapsed / done - elapsed else estimate - elapsed))
            }
            else -> null
        }
        return JSONObject().put("status", status).put("progress", done).put("error", job.opt("error") ?: JSONObject.NULL)
            .put("best", best).put("estimate_seconds", estimate ?: JSONObject.NULL).put("eta_seconds", eta ?: JSONObject.NULL)
    }

    private fun upgrading(p: JSONObject) = p.optJSONObject("upgrade_job")?.optString("status") in setOf("queued", "running")

    private fun upgradeItem(p: JSONObject) = upgradeState(p).put("kind", "upgrade").put("project_id", p.getString("project_id"))
        .put("title", if (p.isNull("name")) p.getString("title") else p.getString("name"))

    private fun upgrade(method: String, id: String): Answer {
        val project = store.read(id) ?: return missing("Project not found")
        val state = upgradeState(project)
        val status = state.getString("status")
        return when (method) {
            "GET" -> json(state)
            "POST" -> when {
                status == "queued" || status == "running" -> Answer(202, JSON, state.toString().byteInputStream())
                state.getBoolean("best") -> error(409, "already_best", "The project is already separated with the best model")
                // first, before anything is queued or downloaded: a phone without the memory never fetches the model
                gigabytes(memory()) < UPGRADE_MEMORY_GB -> error(409, "not_enough_memory",
                    "This phone has {have} GB of memory; improving the quality needs {need} GB"
                        .replace("{have}", gigabytes(memory()).toString()).replace("{need}", UPGRADE_MEMORY_GB.toString()))
                status(project) != "completed" || !File(store.dir(id), project.optString("source", "-")).isFile ->
                    error(409, "source_unavailable", "Improving needs the source audio of a finished project")
                else -> {
                    store.update(id) { it.put("upgrade_job", JSONObject().put("status", "queued").put("progress", 0.0)) }
                    queued()
                    Answer(202, JSON, upgradeState(store.read(id)!!).toString().byteInputStream())
                }
            }
            "DELETE" -> when (status) {
                "queued" -> { store.update(id) { it.remove("upgrade_job") }; json(upgradeState(store.read(id)!!).put("state", "deleted")) }
                "running" -> { store.update(id) { it.getJSONObject("upgrade_job").put("cancel_requested", true) }; json(state.put("state", "cancelling")) }
                else -> error(409, "no_upgrade", "No quality improvement is running")
            }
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

    /** Practice time, as the desktop's version 33 /api/v1/practice: `practice.json` in the store's root, the seconds a
     *  song played (and of them recorded) per local day and project, and the judged takes' numbers; the song's title
     *  is kept with them, so they stay when the project is deleted. Local only. */
    private val practiceFile = File(store.root, "practice.json")

    private fun practice(method: String, body: () -> JSONObject): Answer = synchronized(this) {
        val all = if (practiceFile.isFile) JSONObject(practiceFile.readText()) else JSONObject()
        val days = all.optJSONObject("days") ?: JSONObject() // "<day> <project>" -> the row
        val takes = all.optJSONObject("takes") ?: JSONObject() // "<project> <at>" -> the row
        when (method) {
            "GET" -> json(JSONObject()
                .put("days", JSONArray(days.keys().asSequence().toList().sorted().map { days.getJSONObject(it) }))
                .put("takes", JSONArray(takes.keys().asSequence().toList().map { takes.getJSONObject(it) }.sortedBy { it.getString("at") })))
            "POST" -> {
                val sent = body()
                val day = sent.optString("day"); val project = sent.optString("project_id"); val title = sent.optString("title").trim()
                val playing = sent.optDouble("playing", 0.0); val recording = sent.optDouble("recording", 0.0)
                if (!Regex("""\d{4}-\d{2}-\d{2}""").matches(day) || !Regex("[A-Za-z0-9-]{1,64}").matches(project) || title.length > 300 ||
                    playing !in 0.0..3600.0 || recording !in 0.0..3600.0) return invalid()
                val take = sent.optJSONObject("take")?.let { t ->
                    val at = t.optString("at"); val part = t.optString("part")
                    if (!Regex("""\d{4}-\d{2}-\d{2}T[\d:.]+Z""").matches(at) || at.length > 40 || !Regex("[a-z]{1,20}").matches(part)) return invalid()
                    val row = JSONObject().put("project_id", project).put("at", at).put("day", day).put("title", title).put("part", part)
                    for (name in listOf("on_time", "right_notes", "all_played")) {
                        val value = if (t.isNull(name)) null else t.optDouble(name)
                        if (value != null && value !in 0.0..1.0) return invalid()
                        row.put(name, value ?: JSONObject.NULL)
                    }
                    row
                }
                val key = "$day $project"
                val row = days.optJSONObject(key) ?: JSONObject().put("day", day).put("project_id", project).put("playing", 0.0).put("recording", 0.0)
                days.put(key, row.put("title", title).put("playing", row.getDouble("playing") + playing).put("recording", row.getDouble("recording") + recording))
                if (take != null) takes.put("$project ${take.getString("at")}", take)
                all.put("days", days).put("takes", takes)
                File(store.root, "practice.json.tmp").apply { writeText(all.toString()) }.let { if (!it.renameTo(practiceFile)) { practiceFile.delete(); it.renameTo(practiceFile) } }
                empty()
            }
            else -> missing("Not found")
        }
    }

    // Plugins (the desktop's version 22): page modules from the app's store; their state in plugins.json, a
    // project's data for one in <project>/plugins/<id>.json.
    private val installed = File(store.root, "plugins.json")

    private fun plugins(change: ((JSONObject) -> Unit)? = null): JSONObject = synchronized(this) {
        val all = if (installed.isFile) JSONObject(installed.readText()) else JSONObject()
        if (change != null) { change(all); installed.writeText(all.toString()) }
        all
    }

    private fun plugin(manifest: JSONObject): JSONObject {
        val state = plugins().optJSONObject(manifest.getString("id"))
        return JSONObject(manifest.toString()).put("installed", state != null).put("enabled", state?.optBoolean("enabled") == true)
            .put("error", state?.opt("error") ?: JSONObject.NULL).put("settings", state?.optJSONObject("settings") ?: JSONObject())
            .put("permissions", manifest.optJSONArray("permissions") ?: JSONArray())
    }

    // The desktop's version 31: a plugin that is part of the app (the beat grid, the tuner, the zoom) has its row from
    // its first use, so its settings and data have a place.
    private fun builtin(manifest: JSONObject) {
        val id = manifest.getString("id")
        if (manifest.optBoolean("builtin") && !plugins().has(id)) plugins { it.put(id, JSONObject().put("settings", JSONObject()).put("enabled", true).put("error", JSONObject.NULL)) }
    }

    private fun pluginRoute(method: String, parts: List<String>, body: () -> JSONObject): Answer {
        val id = parts[1]
        val manifest = catalog().firstOrNull { it.getString("id") == id } ?: return missing("Plugin not found")
        builtin(manifest)
        val action = parts.getOrNull(2)
        return when {
            action == null && method == "PUT" -> { // install (the first time) and turn on, or turn off; on again clears an error
                val enabled = body().optBoolean("enabled", false)
                plugins { all -> all.put(id, (all.optJSONObject(id) ?: JSONObject().put("settings", JSONObject())).put("enabled", enabled).put("error", JSONObject.NULL)) }
                json(plugin(manifest))
            }
            action == null && method == "DELETE" -> {
                plugins { it.remove(id) }
                store.all().forEach { p -> store.dir(p.getString("project_id"))?.let { File(it, "plugins/$id.json").delete(); File(it, "plugins/$id").deleteRecursively() } }
                empty()
            }
            action == "settings" && method == "PUT" -> {
                val settings = body().optJSONObject("settings") ?: return invalid()
                if (settings.toString().length > PLUGIN_DATA_BYTES) return error(413, "too_large", "The plugin data is too large")
                if (!plugins().has(id)) return error(409, "plugin_not_installed", "The plugin is not installed")
                plugins { it.getJSONObject(id).put("settings", settings) }
                json(plugin(manifest))
            }
            action == "error" && method == "POST" -> { // the page caught an error in it: off, with the message for its card
                val message = body().optString("message").trim().ifEmpty { "Unknown error" }
                if (plugins().has(id)) plugins { it.getJSONObject(id).put("enabled", false).put("error", message) }
                json(plugin(manifest))
            }
            else -> missing("Not found")
        }
    }

    private fun pluginData(method: String, projectId: String, id: String, body: () -> JSONObject): Answer {
        builtin(catalog().firstOrNull { it.getString("id") == id } ?: return missing("Plugin not found"))
        val dir = store.read(projectId)?.let { store.dir(projectId) } ?: return missing("Project not found")
        if (!plugins().has(id)) return error(409, "plugin_not_installed", "The plugin is not installed")
        val file = File(dir, "plugins/$id.json")
        return when (method) {
            "GET" -> json(JSONObject().put("data", if (file.isFile) JSONObject(file.readText()) else JSONObject()))
            "PUT" -> {
                val data = body().optJSONObject("data") ?: return invalid()
                if (data.toString().length > PLUGIN_DATA_BYTES) return error(413, "too_large", "The plugin data is too large")
                file.parentFile.mkdirs()
                File(dir, "plugins/$id.json.tmp").apply { writeText(data.toString()) }.let { if (!it.renameTo(file)) { file.delete(); it.renameTo(file) } }
                empty()
            }
            else -> missing("Not found")
        }
    }

    /** A plugin's files for a project (the desktop's version 24: Practice's takes), up to its manifest's storage_mb in
     *  all, in <project>/plugins/<id>/; names as the desktop's (lowercase, digits, - and _, one extension). */
    private fun pluginFiles(method: String, projectId: String, id: String, name: String?, body: File?): Answer {
        val manifest = catalog().firstOrNull { it.getString("id") == id } ?: return missing("Plugin not found")
        val dir = store.read(projectId)?.let { store.dir(projectId) } ?: return missing("Project not found")
        if (!plugins().has(id)) return error(409, "plugin_not_installed", "The plugin is not installed")
        val limit = manifest.optLong("storage_mb") * 1024 * 1024
        if (limit == 0L) return error(409, "no_storage", "The plugin keeps no files")
        val folder = File(dir, "plugins/$id")
        val files = folder.listFiles { f -> f.isFile && !f.name.startsWith(".") }.orEmpty().sortedBy { it.name }
        if (name == null) return if (method == "GET") json(JSONObject().put("limit_bytes", limit)
            .put("files", JSONArray(files.map { JSONObject().put("name", it.name).put("bytes", it.length()) }))) else missing("Not found")
        if (!PLUGIN_FILE.matches(name)) return error(400, "invalid_name", "Invalid file name")
        val file = File(folder, name)
        return when (method) {
            "GET" -> if (file.isFile) Answer(200, TYPES[file.extension] ?: "application/octet-stream", file.inputStream()) else missing("File not found")
            "DELETE" -> { file.delete(); empty() }
            "PUT" -> {
                val size = body?.length() ?: 0L
                if (files.filter { it.name != name }.sumOf { it.length() } + size > limit) return error(413, "too_large", "The plugin's files would take more than its space")
                folder.mkdirs()
                val partial = File(folder, ".$name.part")
                if (body != null) body.copyTo(partial, overwrite = true) else partial.writeBytes(ByteArray(0))
                if (!partial.renameTo(file)) { file.delete(); check(partial.renameTo(file)) }
                empty()
            }
            else -> missing("Not found")
        }
    }

    /** As the desktop's save_export: «<title> — mix.flac», then «… mix 2.flac»; a take «… raw take N.flac» with its
     *  mix's number. A file already there is never replaced, the next number is used. */
    private fun export(id: String, query: Map<String, String>, wav: File?): Answer {
        val project = store.read(id) ?: return missing("Project not found")
        val kind = query["kind"]?.takeIf { it == "mix" || it == "raw" } ?: return invalid()
        var number = query["number"]?.let { it.toIntOrNull()?.takeIf { n -> n in 1..100000 } ?: return invalid() } ?: 1
        val rate = wav?.let(::wavRate) ?: return error(415, "unsupported_file", "The export is not a WAV file")
        val title = safeName(if (project.isNull("name")) project.getString("title") else project.getString("name"))
        fun named(what: String, at: Int) = "$title — $what${if (at == 1) "" else " $at"}.flac"
        while (exported(named("raw take", number)) || (kind == "mix" && exported(named("mix", number)))) number++
        val name = named(if (kind == "mix") "mix" else "raw take", number)
        saveExport(wav, rate, name)
        return json(JSONObject().put("name", name).put("number", number).put("folder", exportFolder))
    }

    /** As the desktop's beats, chords and sections routes: GET the state; POST asks for it once (again when failed or
     *  outdated). Beats need the source, chords the stems without vocals and drums (and use the beats when they are
     *  found), sections all the stems, bass, drums and vocals among them. */
    private fun analysis(method: String, id: String, kind: String, analyses: Analyses): Answer {
        val project = store.read(id) ?: return missing("Project not found")
        val state = analyses.state(id, kind)
        val status = state.getString("status")
        val algorithm = if (kind == "beats") Beats.ALGORITHM else Chords.ALGORITHM
        val outdated = status == "done" && state.optJSONObject("result")?.let {
            if (kind == "sections") it.optString("algorithm") != AllInOne.ALGORITHM else it.optInt("algorithm") != algorithm
        } != false
        if (method == "GET") return json(JSONObject(state.toString()).put("outdated", outdated)) // a copy: the runner keeps its own
        if (method != "POST") return missing("Not found")
        if (status != "none" && status != "failed" && !outdated) return Answer(if (status == "done") 200 else 202, JSON, state.toString().byteInputStream())
        val assets = project.getJSONArray("assets").let { a -> (0 until a.length()).map(a::getJSONObject) }.filter { it.getString("asset_type") == "stem" }
        val stems = assets.filter { kind == "beats" || it.optString("stem_name") !in setOf("vocals", "drums") }.map { store.asset(it.getString("asset_id"))?.second }
        val source = store.dir(id)?.let { File(it, project.optString("source", "-")) }
        val start = project.optDouble("start_seconds", 0.0)
        if (status(project) != "completed" || stems.isEmpty() || stems.any { it == null || !it.isFile } || (kind == "beats" && source?.isFile != true))
            return error(409, "source_unavailable", if (kind == "beats") "Beats need the source audio of a finished project" else "Chords need the stems of a finished project")
        if (kind == "sections") {
            val named = assets.associate { it.optString("stem_name") to store.asset(it.getString("asset_id"))?.second }
            if (status(project) != "completed" || !named.keys.containsAll(Analyses.SOLO) || named.values.any { it == null || !it.isFile })
                return error(409, "source_unavailable", "Sections need the stems of a finished project")
            analyses.queue(id, kind, { progress -> analyses.sections(named.mapValues { it.value!! }, start, progress) }, "Could not find the sections of this song")
            return Answer(202, JSON, analyses.state(id, kind).toString().byteInputStream())
        }
        if (kind == "beats") analyses.queue(id, kind, { progress -> analyses.beats(source!!, start, progress) }, "Could not find the beats of this song")
        else {
            val beats = analyses.state(id, "beats").takeIf { it.getString("status") == "done" }?.optJSONObject("result")
                ?.optJSONArray("beats")?.let { b -> (0 until b.length()).map(b::getDouble) }.orEmpty()
            analyses.queue(id, kind, { progress -> analyses.chords(stems.map { it!! }, start, beats, progress) }, "Could not find the chords of this song")
        }
        return Answer(202, JSON, analyses.state(id, kind).toString().byteInputStream())
    }

    /** The desktop's updates check: the releases newer than this version, newest first, each with its Android APK
     *  when it has one. Nothing is installed here: the page links the APK, the browser downloads it, Android asks. */
    private fun updates(): Answer {
        val list = try { JSONArray(releases()) } catch (e: Exception) {
            return error(503, "update_check_failed", "Could not retrieve release information from GitHub")
        }
        val here = releaseNumber(version) ?: listOf(0)
        val newer = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.mapNotNull { item ->
            val tag = item.optString("tag_name")
            val number = releaseNumber(tag)
            if (item.optBoolean("draft") || item.optBoolean("prerelease") || number == null || compare(number, here) <= 0) return@mapNotNull null
            if (item.optString("html_url") != "$RELEASES/tag/$tag") return@mapNotNull null // not from the trusted project
            val assets = item.optJSONArray("assets") ?: JSONArray()
            val apk = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
                .firstOrNull { it.optString("name") == APK }?.optString("browser_download_url")
                ?.takeIf { it == "$RELEASES/download/$tag/$APK" }
            number to JSONObject().put("tag_name", tag).put("name", item.optString("name").take(200))
                .put("notes", item.optString("body").take(20_000)).put("url", "$RELEASES/tag/$tag")
                .put("published_at", item.optString("published_at").take(40)).put("apk", apk ?: JSONObject.NULL)
        }.sortedWith { a, b -> compare(b.first, a.first) }.map { it.second }
        return json(JSONObject().put("current", version).put("mode", platform).put("releases", JSONArray(newer)))
    }

    private fun releaseNumber(tag: String) = Regex("v?(\\d+(?:\\.\\d+)?)").matchEntire(tag)?.groupValues?.get(1)?.split(".")?.map { it.toInt() }

    private fun compare(a: List<Int>, b: List<Int>): Int =
        (0 until maxOf(a.size, b.size)).map { (a.getOrNull(it) ?: -1).compareTo(b.getOrNull(it) ?: -1) }.firstOrNull { it != 0 } ?: 0

    // Reports (the desktop's version 25): exactly what the page shows, sent only when the user presses «Send».
    private val answered = File(store.root, "answers.json")

    private fun answers() = if (answered.isFile) JSONObject(answered.readText()) else JSONObject()

    private fun report(kind: String, stage: String = "", message: String = "") = JSONObject().put("kind", kind)
        .put("version", version).put("platform", platform).put("stage", stage).put("message", message)

    /** A failed project's stage and error summary, without its title, link or file names; null when it has not failed. */
    private fun errorReport(project: JSONObject): Answer? {
        val job = project.getJSONObject("job")
        if (status(project) != "failed") return null
        fun text(o: JSONObject, key: String) = if (o.isNull(key)) "" else o.optString(key)
        val stage = text(job, "current_stage").lowercase().replace(Regex("[^a-z_]"), "").take(40)
        val hidden = listOf(text(project, "input_value"), text(project, "title"), text(project, "name"), text(project, "source_id"))
        return json(report("error_report", stage, cleanText(text(job, "error_summary"), hidden)))
    }

    private fun postReport(request: JSONObject): Answer {
        val kind = request.optString("kind")
        val send = request.opt("send") ?: true
        if (kind !in setOf("install_ok", "error_report") || send !is Boolean) return invalid()
        val payload = if (kind == "install_ok") report(kind) else {
            val project = store.read(request.optString("project_id")) ?: return missing("Project not found")
            val answer = errorReport(project) ?: return error(409, "not_failed", "This project has not failed")
            JSONObject(answer.body.use { String(it.readBytes()) })
        }
        if (send) try { sendReport(payload) } catch (e: java.io.IOException) {
            return error(502, "report_not_sent", "The report could not be sent: check the internet connection")
        }
        if (kind == "install_ok") synchronized(this) { answered.writeText(answers().put("install_ok", if (send) "sent" else "declined").toString()) }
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

    /** As the desktop's POST /api/v1/batches: every line read first (one refused link refuses the batch), then a
     *  queued project each, in one batch. */
    private fun createBatch(body: JSONObject, sources: (String) -> Pair<String, String>): Answer {
        val inputs = body.optJSONArray("inputs")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: return invalid()
        if (inputs.isEmpty()) return invalid()
        if (inputs.size > BATCH_LIMIT) return error(422, "batch_limit_exceeded", "Batch exceeds the configured item limit")
        val read = try {
            inputs.map(sources)
        } catch (e: IllegalArgumentException) {
            return error(422, "invalid_source", e.message ?: "Request data is invalid")
        }
        val batch = java.util.UUID.randomUUID().toString()
        val jobs = read.map { (kind, value) -> store.createRemote(kind, value, batch).getJSONObject("job").getString("job_id") }
        queued()
        return Answer(202, JSON, JSONObject().put("batch_id", batch).put("job_ids", JSONArray(jobs)).toString().byteInputStream())
    }

    private fun batch(id: String): Answer {
        val projects = store.all().filter { it.optString("batch_id") == id }.ifEmpty { return missing("Batch not found") }
        val statuses = projects.map(::status)
        val state = when {
            statuses.all { it == "queued" } -> "queued"
            statuses.any { it in WORKING } -> "processing"
            statuses.all { it == "completed" } -> "completed"
            statuses.any { it == "completed" } -> "partial"
            statuses.all { it == "cancelled" } -> "cancelled"
            else -> "failed"
        }
        return json(JSONObject().put("batch_id", id).put("status", state).put("result_summary", JSONObject.NULL)
            .put("created_at", projects[0].getString("created_at")).put("jobs", JSONArray(projects.map { it.getJSONObject("job") })))
    }

    /** Not started: the project goes; separating: the service stops it at its next chunk and keeps the source. */
    private fun cancel(jobId: String): Answer {
        val project = store.all().firstOrNull { it.getJSONObject("job").getString("job_id") == jobId } ?: return missing("Job not found")
        val id = project.getString("project_id")
        return when (status(project)) {
            "queued" -> { store.delete(id); json(JSONObject().put("state", "deleted")) }
            "downloaded" -> { store.update(id) { it.getJSONObject("job").put("status", "cancelled") }; json(JSONObject().put("state", "cancelled")) }
            "searching", "downloading", "separating" -> { store.update(id) { it.put("cancel_requested", true) }; json(JSONObject().put("state", "cancelling")) }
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
        .put("project_id", p.getString("project_id")).put("title", if (p.isNull("name")) p.getString("title") else p.getString("name")) // optString turns null into "null"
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
    private fun active(p: JSONObject) = status(p) == "queued" || status(p) in WORKING

    private fun busy() = store.all().any { active(it) || upgrading(it) } || analyses?.busy() == true

    private fun storage(): JSONObject {
        val (unused, temporary) = leftovers()
        val unusedBytes = unused.sumOf(::bytes)
        val tempBytes = temporary.sumOf(::bytes)
        val inStore = temporary.filter { it.startsWith(store.root) }.sumOf(::bytes)
        return JSONObject().put("projects_bytes", bytes(store.root) - unusedBytes - inStore).put("unused_bytes", unusedBytes)
            .put("temp_bytes", tempBytes).put("models_bytes", models()).put("busy", busy())
    }

    private fun bytes(file: File) = file.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** As the desktop's storage report: files no project uses (a project folder without its project.json, a file its
     *  project does not list) and temporary ones (a cut-off run's work folder, partial files, the app's cache). The
     *  store's own index files (plugins.json, order.json, sets.json) and anything not named as a project are left alone. */
    private fun leftovers(): Pair<List<File>, List<File>> {
        val unused = mutableListOf<File>()
        val temporary = mutableListOf<File>()
        for (entry in store.root.listFiles().orEmpty()) {
            if (entry.isFile) { if (entry.name.endsWith(".tmp")) temporary += entry; continue }
            if (!ProjectStore.UUID_TEXT.matches(entry.name)) continue
            val project = try { store.read(entry.name) } catch (e: Exception) { continue } // unreadable: not ours to judge
            if (project == null) {
                // an upload writes its file before its project.json: a folder changed within the minute may be one
                if (entry.walkTopDown().none { System.currentTimeMillis() - it.lastModified() < 60_000 }) unused += entry
                continue
            }
            val kept = mutableSetOf("project.json", "plugins", "beats.json", "chords.json", "sections.json", project.optString("source"))
            val assets = project.getJSONArray("assets")
            for (i in 0 until assets.length()) assets.getJSONObject(i).let { a ->
                val id = a.getString("asset_id")
                kept += listOf("$id.${a.optString("media_format")}", "$id.1024.json", "$id.8192.json")
            }
            for (file in entry.listFiles().orEmpty()) if (file.name !in kept) {
                if (file.name == "work" || file.name.endsWith(".part") || file.name.endsWith(".tmp")) temporary += file else unused += file
            }
        }
        temp?.listFiles()?.let { temporary += it }
        return unused to temporary
    }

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

    private fun safeName(text: String) = text.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    /** The rate of a 16-bit stereo PCM WAV with the 44-byte header the page writes (playback.mjs wavFile), else null. */
    private fun wavRate(file: File): Int? {
        if (file.length() < 48) return null
        val head = java.nio.ByteBuffer.wrap(ByteArray(44).also { b -> java.io.DataInputStream(file.inputStream()).use { it.readFully(b) } }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val text = { at: Int -> String(ByteArray(4) { head.get(at + it) }, Charsets.US_ASCII) }
        val ok = text(0) == "RIFF" && text(8) == "WAVE" && text(12) == "fmt " && head.getShort(20).toInt() == 1 &&
            head.getShort(22).toInt() == 2 && head.getShort(34).toInt() == 16 && text(36) == "data"
        return head.getInt(24).takeIf { ok && it in 8000..192000 }
    }

    private fun json(value: Any) = Answer(200, JSON, value.toString().byteInputStream())
    private fun empty() = Answer(204, "text/plain", ByteArray(0).inputStream())
    private fun missing(message: String) = error(404, "not_found", message)
    private fun invalid() = error(422, "invalid_request", "Request data is invalid")

    private fun error(status: Int, code: String, message: String) = Answer(status, JSON,
        JSONObject().put("error", JSONObject().put("code", code).put("message", message)).toString().byteInputStream())

    companion object {
        const val RELEASES_URL = "https://api.github.com/repos/sergeypolevich/einspila/releases?per_page=10"
        private const val RELEASES = "https://github.com/sergeypolevich/einspila/releases" // updates._RELEASE_PAGE_PREFIX
        private const val APK = "Einspila-Android.apk" // a release's signed APK (none until the author's key exists: docs/ANDROID_STORE.md)
        /** analytics.clean_text: the given words (a title, a link; 3 characters or more) left out, secrets redacted,
         *  at most 500 characters. A phone's paths hold no user name, so there is no home folder to hide. */
        fun cleanText(text: String, also: List<String>): String {
            var out = text
            for (word in also.filter { it.length >= 3 }.sortedByDescending { it.length }) out = out.replace(word, "…", ignoreCase = true)
            out = CREDENTIAL.replace(out) { "${it.groupValues[1]}=***" }
            return BEARER.replace(out, "Bearer ***").take(500)
        }
        private val CREDENTIAL = Regex("(?i)\\b(password|passwd|token|secret|cookie|authorization|api[_-]?key|access[_-]?key)\\b(\\s*[:=]\\s*|\\s+)(?:bearer\\s+)?([^\\s,;]+)")
        private val BEARER = Regex("(?i)\\bbearer\\s+[^\\s,;]+")
        const val JSON = "application/json"
        const val UPLOAD_LIMIT_MB = 500
        const val BATCH_LIMIT = 25 // the desktop's default
        const val PLUGIN_DATA_BYTES = 64 * 1024 // as the desktop: trim bounds, EQ bands, edited chords
        private val WORKING = setOf("searching", "downloading", "downloaded", "separating")
        const val SECONDS_PER_AUDIO_SECOND = 4.7 // measured on the POCO C81 Pro, the floor phone
        const val UPGRADE_MODEL = "bs_roformer_sw" // the desktop's BEST_MODEL
        const val UPGRADE_MEMORY_GB = 8 // one window peaks at 4.1 GB in ONNX Runtime (export_bs_roformer.py), 1 GB of it weights
        // shortcut: 12 s per audio second on the desktop's CPU, about 3x that on a phone; measure on an 8 GB phone when one is at hand
        const val UPGRADE_SECONDS_PER_AUDIO_SECOND = 40.0

        /** The memory a phone is sold with: Android reports less (the kernel's share), 3.6 GiB for a 4 GB phone. */
        fun gigabytes(bytes: Long) = listOf(1, 2, 3, 4, 6, 8, 12, 16, 24, 32).firstOrNull { bytes <= it * (1L shl 30) } ?: (bytes shr 30).toInt()
        private val PLUGIN_FILE = Regex("[a-z0-9][a-z0-9_-]{0,79}\\.[a-z0-9]{1,10}") // storage._PLUGIN_FILE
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
