package audiostems.api

import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * The app's JSON Lines log, one event per line with the desktop log's fields (app.jsonl): what was separated, how
 * long each step took and what failed, so speed and errors come from the phone, not from the user's memory.
 * Nothing leaves the phone; it holds no audio and no file names, only sizes, formats and times.
 */
class EventLog(private val file: File) {
    fun write(event: String, fields: Map<String, Any?> = emptyMap(), level: String = "INFO", message: String = event) = synchronized(this) {
        val line = JSONObject().put("timestamp", Instant.now().toString()).put("level", level).put("module", module)
            .put("event", event).put("ClientID", JSONObject.NULL).put("message", message)
        for ((key, value) in fields) line.put(key, value ?: JSONObject.NULL)
        file.parentFile?.mkdirs()
        // shortcut: one 10 MB backup instead of the desktop's five; enough for a phone, widen if logs get cut
        if (file.length() > MAX_BYTES) file.renameTo(File(file.path + ".1"))
        file.appendText(line.toString() + "\n")
    }

    companion object {
        private const val MAX_BYTES = 10L * 1024 * 1024

        var module = "android" // the iPhone app says "ios"

        /** The process's peak memory in MB (Linux and Android; the iPhone app sets its own), or null elsewhere. */
        var peakMemoryMb: () -> Long? = {
            runCatching { File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }.split(Regex("\\s+"))[1].toLong() / 1024 }.getOrNull()
        }
    }
}
