package audiostems.app

import ai.onnxruntime.NativeRuntime
import ai.onnxruntime.OrtEnvironment
import audiostems.api.Analyses
import audiostems.api.Answer
import audiostems.api.EventLog
import audiostems.api.LocalApi
import audiostems.api.ModelFile
import audiostems.api.Page
import audiostems.api.ProjectStore
import audiostems.api.Worker
import audiostems.api.next
import audiostems.engine.AllInOne
import audiostems.engine.BeatThis
import audiostems.engine.OrtCore
import audiostems.engine.OrtMasks
import audiostems.engine.Weights
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.toNSData
import java.util.ArrayDeque
import kotlin.concurrent.thread
import kotlinx.cinterop.autoreleasepool
import org.json.JSONArray
import org.json.JSONObject
import platform.Foundation.NSData

/** What the app's Swift side does for the shared logic. Called on any thread. */
interface Phone {
    /** The file's sound as a stereo float WAV (44-byte header) at its own rate, which it returns; 0 when it cannot. */
    fun decode(input: String, output: String): Int
    /** A 16-bit stereo WAV with a 44-byte header as FLAC. */
    fun encodeFlac(wav: String, flac: String, rate: Int): Boolean
    fun share(paths: List<String>)
    /** A short text over the page. */
    fun message(text: String)
    /** The phone reports severe heat. */
    fun hot(): Boolean
    fun peakMemoryMb(): Long
    /** The queue's current line and share for the system's progress; null once nothing is being worked on. */
    fun working(text: String?, share: Double)
}

/**
 * The app behind the page, as Android's MainActivity and SeparationService: it answers every request of the web view
 * ([answer]) and works the queue on a thread of its own. [web] is the page's folder in the app, [networks] the ONNX
 * files; [data] keeps the projects, the log and the downloaded weights, [temp] what may be deleted at any time, [exports] the
 * folder the Files app shows. [languages] are the phone's, the first one preferred; [memory] the phone's in bytes.
 */
class IosApp(
    private val phone: Phone, runtime: NativeRuntime, private val web: String, private val networks: String, data: String,
    temp: String, private val exports: String, private val languages: String, private val memory: Long, private val version: String,
) {
    private val data = File(data)
    private val temp = File(temp)
    private val store = ProjectStore(File(data, "projects"))
    private val log = EventLog(File(data, "logs/app.jsonl"))
    private val uploads = HashMap<String, ArrayDeque<File>>() // the files the page sent or another app shared, by name

    /** The language chosen in the page's Settings (its cookie; WKWebView keeps none for the app's own scheme). */
    var language: String? = null

    private val model = ModelFile(File(data, "models/htdemucs.safetensors"),
        "https://huggingface.co/adefossez/HTDemucs/resolve/cbc8a9b1a87023b7fd74e7b3412e6321c0eab003/955717e8.safetensors", MODEL_SHA256, 84_025_440)
    private val roformer = ModelFile(File(data, "models/BS-Roformer-SW.ckpt"),
        "https://github.com/nomadkaraoke/python-audio-separator/releases/download/model-configs/BS-Roformer-SW.ckpt", ROFORMER_SHA256, 699_412_152)

    private val analyses = Analyses(store, { file ->
        File.createTempFile("analysis", ".wav", this.temp).also { wav -> try { decode(file, wav) } catch (e: Throwable) { wav.delete(); throw e } }
    }, log, { signal, progress -> BeatThis(File(networks, "beat_this.onnx").readBytes()).use { it.logits(signal, progress) } },
        { spect, frames, progress -> AllInOne.logits(spect, frames, AllInOne.MODELS.map { name -> { File(networks, name).readBytes() } }, progress) })

    private val api = LocalApi(store, picked = ::picked, queued = ::separate, share = ::share,
        bodies = { id -> File(this.temp, "bodies/$id").takeIf { BODY_ID.matches(id) && it.isFile } },
        exported = { File(exports, it).exists() }, saveExport = ::saveExport, sources = Sources.read, catalog = ::plugins, analyses = analyses,
        temp = this.temp, models = { File(this.data, "models").listFiles { it.isFile }.orEmpty().sumOf { it.length() } }, version = version,
        sendReport = ::sendReport, releases = ::releases, memory = { memory }, platform = "ios", exportFolder = "Einspila")

    init {
        OrtEnvironment.native = runtime
        EventLog.module = "ios"
        EventLog.peakMemoryMb = { phone.peakMemoryMb() }
        Sources.preferred = "audio/mp4" // AVFoundation opens no WebM
        File(data, "models").mkdirs()
        this.temp.mkdirs()
        worker().recover() // nothing else runs yet
    }

    /** What the app knows of the phone, for the log. */
    fun started(device: String, system: String) {
        log.write("app_started", mapOf("app_version" to version, "device" to device, "ios" to system, "memory_mb" to memory / 1048576))
        separate()
    }

    // The page

    /** The answer to the web view's request, its body read with [read]. */
    fun answer(method: String, path: String, query: Map<String, String>, headers: Map<String, String>): Answer = try {
        when {
            path.startsWith("/api/v1/") -> {
                fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
                if (path == "/api/v1/uploads") header("X-Filename")?.let { name ->
                    header("X-Body-File")?.takeIf { BODY_ID.matches(it) }?.let { keep(java.net.URLDecoder.decode(name, "UTF-8"), File(temp, "bodies/$it")) }
                }
                api.handle(method, path, query, headers)
            }
            path == "/" || path == "/index.html" -> page()
            else -> asset(path.removePrefix("/"))
        }
    } catch (e: Exception) { // an exception must not leave Kotlin: it would end the app
        log.write("request_failed", mapOf("path" to path, "error_type" to e.javaClass.name, "exception" to e.stackTraceToString().take(4000)), "ERROR")
        Answer(500, "text/plain", ByteArray(0).inputStream())
    }

    /** The next bytes of an answer, at most [size]; null at its end. */
    fun read(answer: Answer, size: Int): NSData? {
        val bytes = ByteArray(size)
        val count = runCatching { answer.body.read(bytes) }.getOrDefault(-1)
        return if (count < 0) null else (if (count == size) bytes else bytes.copyOf(count)).toNSData()
    }

    fun close(answer: Answer) { runCatching { answer.body.close() } }

    private fun web(path: String): String? = File(web, path).takeIf { it.isFile }?.readText()

    private fun page(): Answer {
        val code = Page.choose(language, languages, Page.offered(::web))
        // as the desktop and Android: the page may load from and talk to the app only, so a plugin cannot send anything out
        val headers = mapOf("Cache-Control" to "no-cache",
            "Content-Security-Policy" to "connect-src 'self'; img-src 'self' data:; media-src 'self' blob:; form-action 'self'")
        return Answer(200, "text/html", Page.render(code, ::web).byteInputStream(), headers)
    }

    private fun asset(path: String): Answer {
        val file = File(web, path).takeIf { ".." !in path.split("/") && it.isFile }
            ?: return Answer(404, "text/plain", ByteArray(0).inputStream())
        return Answer(200, TYPES[file.extension] ?: "application/octet-stream", file.inputStream(),
            mapOf("Cache-Control" to "no-cache", "Content-Length" to "${file.length()}"))
    }

    private fun plugins() = File(web, "plugins").listFiles().orEmpty()
        .mapNotNull { web("plugins/${it.name}/manifest.json")?.let(::JSONObject) }.sortedBy { it.optInt("order", 99) }

    private fun translate(text: String): String = Page.choose(language, languages, Page.offered(::web))
        .let { web("i18n/$it.json") }?.let { JSONObject(it).optString(text, text) } ?: text

    // Files in and out

    private fun keep(name: String, file: File) = synchronized(uploads) { uploads.getOrPut(name) { ArrayDeque() }.add(file) }

    /** The file the page sent under that name, deleted once read. */
    private fun picked(name: String): InputStream? {
        val file = synchronized(uploads) { uploads[name]?.poll() }?.takeIf { it.isFile } ?: return null
        val input = file.inputStream()
        return object : InputStream() {
            override fun read() = input.read()
            override fun read(b: ByteArray, off: Int, len: Int) = input.read(b, off, len)
            override fun close() { input.close(); file.delete() }
        }
    }

    /** A file another app opened here ([path], a copy of its own) as a queued project; a message when it cannot be. */
    fun opened(path: String, name: String) {
        keep(name, File(path))
        val status = answer("POST", "/api/v1/uploads", emptyMap(), mapOf("X-Filename" to java.net.URLEncoder.encode(name, "UTF-8"))).status
        log.write("shared", mapOf("files" to 1, "statuses" to "$status"))
        if (status == 413) phone.message(translate("The file is larger than {limit} MB").replace("{limit}", "${LocalApi.UPLOAD_LIMIT_MB}"))
        else if (status != 202) phone.message(translate("The request failed"))
    }

    /** «Share» takes files by their names: each under its own in a folder of the moment. */
    private fun share(files: List<Pair<File, String>>) {
        val folder = File(temp, "share").apply { deleteRecursively(); mkdirs() }
        phone.share(files.map { (file, name) -> File(folder, name).also { if (platform.posix.link(file.path, it.path) != 0) file.copyTo(it) }.path })
    }

    private fun saveExport(wav: File, rate: Int, name: String) {
        val partial = File.createTempFile("export", ".flac", temp)
        File(exports).mkdirs()
        if (!phone.encodeFlac(wav.path, partial.path, rate) || !partial.renameTo(File(exports, name))) {
            partial.delete()
            throw IOException("the export could not be written")
        }
        // the translations say where Android keeps it; here it is the app's own folder in Files
        phone.message(translate("Saved to Music/Einspila: {name}").replace("Music/Einspila", "Einspila").replace("{name}", name))
    }

    /** As Android's: the GitHub release list (at most 2 MB), read when the user checks for updates. */
    private fun releases(): String {
        val connection: HttpURLConnection = URL(LocalApi.RELEASES_URL).openConnection()
        connection.readTimeout = 10_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "Einspila-Updater")
        try {
            if (connection.responseCode !in 200..299) throw IOException("GitHub answered ${connection.responseCode}")
            val bytes = connection.inputStream.use { it.readBytes() }
            if (bytes.size > 2 * 1024 * 1024) throw IOException("the release list is too large")
            return bytes.decodeToString()
        } finally {
            connection.disconnect()
        }
    }

    /** As Android's: one POST to the author's receiver (PRIVACY.md); an answer other than 2xx throws. */
    private fun sendReport(report: JSONObject) {
        val connection: HttpURLConnection = URL("https://audio-stems-reports.sergey-polevich.workers.dev/v1/report").openConnection() // analytics.REPORT_URL
        connection.requestMethod = "POST"
        connection.readTimeout = 15_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("User-Agent", "Einspila")
        connection.outputStream.use { it.write(report.toString().toByteArray()) }
        try {
            if (connection.responseCode !in 200..299) throw IOException("the receiver answered ${connection.responseCode}")
        } finally {
            connection.disconnect()
        }
    }

    // The queue

    private val lock = Any()
    private var running = false
    private var downloading = false

    private fun decode(input: File, output: File): Int =
        phone.decode(input.path, output.path).also { if (it <= 0) throw IOException("AVFoundation could not decode the file") }

    private fun worker() = Worker(store, ::decode, ::core, { }, log,
        { wav, flac -> if (!phone.encodeFlac(wav.path, flac.path, Worker.RATE)) throw IOException("the FLAC encoder failed") }, model,
        hot = { phone.hot() }, fetch = Sources.fetch, upgradeModel = roformer, masks = ::masks)

    /** Works the queue unless that is going on already. */
    fun separate() {
        synchronized(lock) {
            if (running) return
            running = true
        }
        thread(name = "separation") { work() }
    }

    private fun waiting(worker: Worker) = store.nextQueued() != null || worker.nextUpgrade() != null

    private fun work() {
        val worker = worker()
        val progress = { share: Double ->
            downloading = share < 1.0
            if (downloading) phone.working(translate("Downloading the separation model: {percent}%").replace("{percent}", "${(share * 100).toInt()}"), share)
        }
        model.progress = progress
        roformer.progress = progress
        if (waiting(worker)) phone.working(translate("Separating stems"), 0.0)
        var watching = true
        val ticker = thread(name = "progress") { while (watching) { autoreleasepool { show() }; Thread.sleep(2000) } }
        while (true) {
            if (autoreleasepool { worker.runNext() }) continue
            synchronized(lock) { if (!waiting(worker)) running = false } // an upload made just now is seen here or starts a new run
            if (!running) break
        }
        watching = false
        ticker.join()
        phone.working(null, 1.0)
    }

    /** The song being worked on, as Android's notification shows it. */
    private fun show() {
        if (downloading) return
        val queue = api.handle("GET", "/api/v1/queue").body.use { JSONArray(it.readBytes().decodeToString()) }
        val item = (0 until queue.length()).map(queue::getJSONObject).firstOrNull { it.getString("status") in setOf("searching", "downloading", "separating", "running") } ?: return
        val title = item.getString("title")
        val text = when {
            item.getString("status") !in setOf("separating", "running") -> translate("Downloading audio") + ": " + title
            store.read(item.getString("project_id"))?.optBoolean("paused") == true -> translate("Paused until the phone cools down: {title}").replace("{title}", title)
            else -> translate("Separating: {title}").replace("{title}", title)
        }
        phone.working(text, item.optDouble("progress", 0.0))
    }

    /** The cache of built weights, its name changing with the recipes and the file; the older ones go. */
    private fun cache(name: String, recipes: String, sha256: String): File {
        val key = java.security.MessageDigest.getInstance("SHA-256").digest((recipes + sha256).toByteArray()).take(6).joinToString("") { "%02x".format(it) }
        val folder = File(data, "models")
        folder.listFiles { it.name.startsWith("$name-") && it.name != "$name-$key.f32" }?.forEach { it.delete() }
        return File(folder, "$name-$key.f32")
    }

    private fun network(name: String) = File(networks, name).also { if (!it.isFile) throw FileNotFoundException(it.path) }

    private fun core(): OrtCore {
        val recipes = network("htdemucs_weights.json").readText()
        val started = System.nanoTime()
        val weights = Weights.cached(model.file, JSONObject(recipes).getJSONObject("constants"), cache("htdemucs", recipes, MODEL_SHA256))
        val built = System.nanoTime()
        return OrtCore.withWeights(network("htdemucs_graph.onnx").readBytes(), weights).also {
            log.write("network_built", mapOf("weights_seconds" to (built - started) / 1e9, "session_seconds" to (System.nanoTime() - built) / 1e9))
        }
    }

    private fun masks(): OrtMasks {
        val recipes = network("bs_roformer_weights.json").readText()
        return OrtMasks(network("bs_roformer_graph.onnx").readBytes(), Weights.fromCheckpoint(roformer.file, JSONObject(recipes), cache("bs_roformer", recipes, ROFORMER_SHA256)))
    }

    private companion object {
        const val MODEL_SHA256 = "d9fa14133cfcc034a6758923bb3a8ca9f8dfd0b582134643bbf83f72c17576dd"
        const val ROFORMER_SHA256 = "24e7d35ee9c64415673d3fd33e06a67cac2c103c5df6267ba1576459c775916e"
        val BODY_ID = Regex("[0-9a-f-]{36}")
        val TYPES = mapOf("html" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript", "css" to "text/css", "json" to "application/json",
            "svg" to "image/svg+xml", "md" to "text/markdown", "txt" to "text/plain", "png" to "image/png", "woff2" to "font/woff2")
    }
}
