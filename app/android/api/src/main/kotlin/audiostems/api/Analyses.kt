package audiostems.api

import audiostems.engine.BeatThis
import audiostems.engine.Resampled
import audiostems.engine.WavSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The desktop's analysis runner (analysis.py) on the phone: one background thread works the analyses of projects
 * (chords) in turn. A finished or failed one is kept in `<project>/<kind>.json`; a queued or running one only in
 * memory, so an analysis the app was closed during is simply asked for again.
 * [beatLogits] runs beat_this (engine/BeatThis.kt) on a 22.05 kHz mono signal.
 * [decoded] gives a stem as a stereo 44.1 kHz WAV: the file itself when it is one, else a decoded copy deleted after.
 */
class Analyses(
    private val store: ProjectStore,
    private val decoded: (File) -> File = { it },
    private val log: EventLog? = null,
    private val beatLogits: (signal: FloatArray, progress: (Double) -> Unit) -> Pair<FloatArray, FloatArray> = { _, _ -> error("no beat model") },
) {
    private val active = ConcurrentHashMap<String, JSONObject>()
    private val runner = Executors.newSingleThreadExecutor { Thread(it, "analysis").apply { isDaemon = true } }

    fun busy() = active.isNotEmpty()

    /** {status, progress, result, error}: none, queued, running, done or failed. */
    fun state(id: String, kind: String): JSONObject = active["$id/$kind"]
        ?: store.dir(id)?.let { File(it, "$kind.json") }?.takeIf { it.isFile }?.let { JSONObject(it.readText()) }
        ?: state("none")

    // a new object for every change: the page's GET reads one while the runner moves on
    private fun state(status: String, progress: Double = 0.0, result: Any? = null, error: String? = null) = JSONObject()
        .put("status", status).put("progress", progress).put("result", result ?: JSONObject.NULL).put("error", error ?: JSONObject.NULL)

    fun queue(id: String, kind: String, work: (progress: (Double) -> Unit) -> JSONObject, failure: String) {
        val key = "$id/$kind"
        active[key] = state("queued")
        runner.execute {
            active[key] = state("running")
            val done = try {
                state("done", 1.0, work { active[key] = state("running", it) })
            } catch (e: Exception) {
                log?.write("${kind}_analysis_failed", mapOf("project_id" to id, "error_type" to e.javaClass.name,
                    "exception" to e.stackTraceToString().take(4000)), "ERROR", "Analysis failed")
                state("failed", error = failure)
            }
            store.dir(id)?.takeIf { it.isDirectory }?.let { File(it, "$kind.json").writeText(done.toString()) }
            active.remove(key)
        }
    }

    /** analysis.detect_beats: the source at 22.05 kHz mono, beat_this's logits, the chain, tempo runs and bars. */
    fun beats(source: File, start: Double, progress: (Double) -> Unit): JSONObject {
        val started = System.nanoTime()
        val wav = decoded(source)
        val signal = try {
            WavSource(wav).use { wavSource ->
                val input = if (wavSource.rate == BeatThis.RATE) wavSource else Resampled(wavSource, wavSource.frames, wavSource.rate, BeatThis.RATE)
                val frames = if (input is Resampled) input.length else wavSource.frames
                val mono = FloatArray(frames)
                val left = FloatArray(CHUNK)
                val right = FloatArray(CHUNK)
                for (at in 0 until frames step CHUNK) {
                    val n = minOf(CHUNK, frames - at)
                    input.read(at, n, left, right, 0)
                    for (k in 0 until n) mono[at + k] = (left[k] + right[k]) / 2
                }
                mono
            }
        } finally {
            if (wav != source) wav.delete()
        }
        progress(0.15)
        val read = System.nanoTime()
        val (beat, downbeat) = beatLogits(signal) { progress(0.15 + 0.8 * it) }
        val model = System.nanoTime()
        val track = Beats.track(beat, BeatThis.peaks(beat))
        val result = Beats.songResult(track, Beats.bars(track.beats, downbeat), start)
        log?.write("beats_analysis_completed", mapOf("audio_seconds" to signal.size.toDouble() / BeatThis.RATE, "read_seconds" to (read - started) / 1e9,
            "model_seconds" to (model - read) / 1e9, "track_seconds" to (System.nanoTime() - model) / 1e9, "peak_memory_mb" to EventLog.peakMemoryMb()))
        return result
    }

    /** analysis.detect_chords: the stems summed, chords in song time, on the beats when they are known. */
    fun chords(stems: List<File>, start: Double, beats: List<Double>, progress: (Double) -> Unit): JSONObject {
        val started = System.nanoTime()
        var mix = FloatArray(0)
        // In parallel: decoding a FLAC stem is most of the time and takes one core.
        val wavs = stems.map { CompletableFuture.supplyAsync { decoded(it) } }
        try {
            for (i in stems.indices) {
                WavSource(wavs[i].join()).use { source ->
                    require(source.rate == 44100) { "stems are stored at 44.1 kHz" }
                    if (source.frames > mix.size) mix = mix.copyOf(source.frames)
                    val left = FloatArray(CHUNK)
                    val right = FloatArray(CHUNK)
                    for (at in 0 until source.frames step CHUNK) {
                        val n = minOf(CHUNK, source.frames - at)
                        source.read(at, n, left, right, 0)
                        for (k in 0 until n) mix[at + k] += (left[k] + right[k]) / 2
                    }
                }
                progress(0.8 * (i + 1) / stems.size)
            }
        } finally {
            for ((i, wav) in wavs.withIndex()) runCatching { wav.join() }.getOrNull()?.takeIf { it != stems[i] }?.delete()
        }
        val read = System.nanoTime()
        val found = Chords.detect(mix, beats.map { it + start })
        log?.write("chords_analysis_completed", mapOf("audio_seconds" to mix.size / 44100.0, "stems" to stems.size,
            "read_seconds" to (read - started) / 1e9, "detect_seconds" to (System.nanoTime() - read) / 1e9))
        val spans = JSONArray()
        for ((from, to, chord) in found) {
            if (to - start > 0) spans.put(JSONObject().put("start", round3(maxOf(0.0, from - start))).put("end", round3(to - start)).put("chord", chord))
        }
        return JSONObject().put("chords", spans).put("algorithm", Chords.ALGORITHM)
    }

    private fun round3(value: Double) = Math.round(value * 1000) / 1000.0

    private companion object {
        const val CHUNK = 65536
    }
}
