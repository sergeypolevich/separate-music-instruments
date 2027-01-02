package audiostems.desktop

import audiostems.api.ProjectStore
import audiostems.api.Worker
import audiostems.app.Sources
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/** The desktop's queue: the phones' Worker (downloads first, then one separation at a time), separating by the
 *  desktop's PyTorch model in a Python process per song (docs/NATIVE.md: ONNX Runtime was slower there).
 *  [app] is the folder with audio_stems and its .venv; [wake] after an upload or a batch. */
class DesktopWorker(store: ProjectStore, private val app: File, private val model: String = "hdemucs_mmi", private val python: File = python(app)) {
    private val lock = Object()
    private var pending = false
    private val worker = Worker(store, { _, _ -> error("decoded by Python") }, { error("separated by Python") },
        onError = { System.err.println("separation failed: ${it.stackTraceToString()}") }, fetch = Sources.fetch, external = ::separate)

    fun start() = thread(isDaemon = true, name = "separation") {
        worker.recover()
        while (true) {
            synchronized(lock) { pending = false }
            while (worker.runNext()) Unit
            synchronized(lock) { while (!pending) lock.wait() }  // a wake while running leaves pending set: no wait
        }
    }

    fun wake() = synchronized(lock) { pending = true; lock.notifyAll() }

    private fun separate(source: File, work: File, progress: (Double) -> Unit): Pair<Map<String, File>, Float> {
        val log = File(work, "separator.log")
        val process = ProcessBuilder(python.path, "-I", "-c", SCRIPT, app.path, source.path, work.path, model)
            .redirectError(log).start()
        var result: JSONObject? = null
        var message: String? = null
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                when {
                    line.startsWith("progress ") -> progress(line.removePrefix("progress ").toDouble())
                    line.startsWith("error ") -> message = line.removePrefix("error ")
                    line.startsWith("{") -> result = JSONObject(line)
                }
            }
        } catch (e: Throwable) {  // cancelled: the model (Demucs runs in a child of its own) must not go on alone
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly().waitFor()
            throw e
        }
        process.waitFor()
        result?.let { r ->
            val stems = r.getJSONObject("stems")
            return stems.keySet().associateWith { File(stems.getString(it)) } to r.getDouble("level").toFloat()
        }
        message?.let { throw Worker.Failed(it) }
        throw IllegalStateException("separator exited with ${process.exitValue()}: ${log.readText().takeLast(1500)}")
    }

    companion object {
        private const val SCRIPT = "import sys; sys.path.insert(0, sys.argv[1]); from audio_stems.separator import main; sys.exit(main(sys.argv[2:]))"

        fun python(app: File): File = File(app, if (File(app, ".venv/Scripts").isDirectory) ".venv/Scripts/python.exe" else ".venv/bin/python3")

        /** The app folder (audio_stems and its .venv) at or above [from]: the repository's app/ while in development. */
        fun find(from: File): File? = generateSequence(from.absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "app")) }.firstOrNull { File(it, "audio_stems/separator.py").isFile }
    }
}
