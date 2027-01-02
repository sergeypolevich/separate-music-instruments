package audiostems.ui

import org.json.JSONObject
import java.io.File

/** What the page kept in the browser (localStorage, cookies): theme, accent, language, the model, each project's
 *  master volume… One JSON file, replaced whole on every change so a crash never leaves half of it. */
class Prefs(private val file: File) {
    private val values = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

    fun string(key: String, default: String) = synchronized(this) { values.optString(key, default) }
    fun float(key: String, default: Float) = synchronized(this) { values.optDouble(key, default.toDouble()).toFloat() }
    fun boolean(key: String, default: Boolean) = synchronized(this) { values.optBoolean(key, default) }

    fun put(key: String, value: Any) = synchronized(this) {
        values.put(key, value)
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp").apply { writeText(values.toString(1)) }
        if (!temporary.renameTo(file)) { file.delete(); temporary.renameTo(file) }
    }
}

/** The open project's player, for the window's hotkeys (app.js activeControls). */
interface Controls {
    fun toggle()
    fun seekBy(seconds: Double)
    fun seekTo(seconds: Double)
    fun toStartAndPause()
    fun nudgeMaster(percent: Int)
    fun nudgeGain(percent: Int)
    fun press(solo: Boolean)
    fun select(stem: String)
    fun cycle(step: Int)
    fun clearLoop()
}
