package audiostems.api

import audiostems.engine.Core
import audiostems.engine.Resampled
import audiostems.engine.Roformer
import audiostems.engine.Separator
import audiostems.engine.WavSource
import audiostems.engine.WavStemSink
import audiostems.engine.WavWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.pow

/**
 * Separates the queue one project at a time, as the desktop's worker does for a local file: the source decoded
 * ([decode] writes a stereo float WAV at the file's rate and returns the rate), read at 44.1 kHz, separated by
 * [core], the stems stored with one shared gain so nothing clips, then where the music starts and the waveform peaks.
 * The project's status goes queued → separating → completed, cancelled (when the user asked; the source stays) or
 * failed (with the desktop's message, which the page translates). Temporary files go with the run. [encode] turns a
 * stored 16-bit WAV stem into FLAC (the second file); without it, or should it fail, the stem stays WAV. [model] is
 * fetched before the first separation needs it. While [hot] (the phone reports severe heat) the separation waits
 * between chunks, with `paused` in the project, and still stops when cancelled.
 * «Improve quality» (the desktop's upgrade_project) runs once no separation waits: the source separated again by
 * BS-RoFormer SW ([masks], its checkpoint [upgradeModel] fetched first) into six stems that replace the project's.
 * [external] separates in another process instead of [decode] and [core] (the desktop's PyTorch models).
 */
/** A YouTube song's audio: the project, its folder and a progress callback (which throws when the user cancels). */
typealias Fetch = (project: JSONObject, folder: File, progress: (Double) -> Unit) -> Worker.Fetched

class Worker(
    private val store: ProjectStore,
    private val decode: (File, File) -> Int,
    private val core: () -> Core,
    private val onError: (Throwable) -> Unit = {},
    private val log: EventLog? = null,
    private val encode: ((File, File) -> Unit)? = null,
    private val model: ModelFile? = null,
    private val hot: () -> Boolean = { false },
    private val coolMillis: Long = 10_000,
    private val fetch: Fetch? = null,
    private val retryDelays: List<Long> = listOf(3_000, 6_000),
    private val upgradeModel: ModelFile? = null,
    private val masks: (() -> (FloatArray) -> FloatArray)? = null,
    private val external: Separate? = null,
) {
    /** A separation of [source] into float WAV stems in [work], by stem name, and the level its input was scaled to
     *  (storage divides it back out); [progress] throws when the user cancels. [Failed] carries the user's message. */
    fun interface Separate { fun run(source: File, work: File, progress: (Double) -> Unit): Pair<Map<String, File>, Float> }

    /** A YouTube song's audio, from [fetch]: its video id, title and file (source.<ext> in the project's folder). */
    class Fetched(val sourceId: String, val title: String, val file: File)

    /** A download that failed with the desktop's message; [transient] ones are tried again (3 tries in all). */
    class FetchFailed(message: String, val transient: Boolean, cause: Throwable? = null) : Exception(message, cause)

    private class Cancelled : Exception()
    private var network: Core? = null // built once for the songs in the queue, closed when it is empty

    /** The network's memory back (about 1 GB); [runNext] does it when no song waits. */
    fun release() {
        (network as? AutoCloseable)?.close()
        network = null
    }
    class Failed(message: String) : Exception(message)

    /** After the app was stopped mid-run: a separation that was going on starts again, or ends cancelled when asked. */
    fun recover() {
        for (project in store.all().filter { it.getJSONObject("job").getString("status") in setOf("separating", "searching", "downloading") }) {
            val id = project.getString("project_id")
            if (project.optBoolean("cancel_requested")) finish(id, "cancelled", null)
            else store.update(id) { it.getJSONObject("job").put("status", "queued").put("current_stage", JSONObject.NULL); it.put("progress", 0.0) }
        }
        for (project in store.all().filter { it.optJSONObject("upgrade_job")?.optString("status") == "running" }) {
            val id = project.getString("project_id")
            if (project.getJSONObject("upgrade_job").optBoolean("cancel_requested")) store.update(id) { it.remove("upgrade_job") }
            else store.update(id) { it.put("upgrade_job", JSONObject().put("status", "queued").put("progress", 0.0)) }
        }
    }

    /** Separates the next queued project; false when none waits. */
    fun runNext(): Boolean {
        val project = store.nextQueued() ?: return nextUpgrade()?.let { upgrade(it); true } ?: false.also { release() }
        if (!project.has("source")) return true.also { download(project) }
        val id = project.getString("project_id")
        val dir = store.dir(id)!!
        val work = File(dir, "work").apply { deleteRecursively(); mkdirs() }
        store.update(id) {
            it.getJSONObject("job").put("status", "separating").put("current_stage", "separation").put("error_summary", JSONObject.NULL)
            it.put("progress", 0.0).put("separation_started_at", Instant.now().toString()).remove("cancel_requested")
        }
        val source = File(dir, project.getString("source"))
        val started = System.nanoTime()
        val stats = mutableMapOf<String, Any?>("job_id" to project.getJSONObject("job").getString("job_id"),
            "batch_id" to project.getString("batch_id"), "source_format" to source.extension, "source_bytes" to source.length())
        log?.write("separation_started", stats)
        try {
            val (stems, level) = external?.run(source, work) { done ->
                if (store.read(id)?.optBoolean("cancel_requested") != false) throw Cancelled()
                store.update(id) { it.put("progress", done) }
            } ?: (separate(id, source, work, stats) to 1f)
            val storing = System.nanoTime()
            store(id, dir, stems, stats, level = level)
            stats["store_seconds"] = seconds(storing)
            log?.write("separation_completed", done(stats, started))
        } catch (_: Cancelled) {
            finish(id, "cancelled", null)
            log?.write("separation_cancelled", done(stats, started))
        } catch (e: Failed) {
            finish(id, "failed", e.message)
            log?.write("separation_failed", done(stats, started) + ("error" to e.message), "ERROR", e.message!!)
        } catch (e: Throwable) { // out of memory too: the queue goes on
            onError(e)
            val message = if (store.root.usableSpace < MIN_FREE_BYTES) DISK_FULL else "The separation failed."
            finish(id, "failed", message)
            log?.write("separation_failed", done(stats, started) + mapOf("error_type" to e.javaClass.name,
                "exception" to e.stackTraceToString().take(4000)), "ERROR", message)
        } finally {
            work.deleteRecursively()
        }
        return true
    }

    /** The desktop's download phase for a YouTube search or link: queued → searching/downloading → downloaded. */
    private fun download(project: JSONObject) {
        val id = project.getString("project_id")
        val searching = project.getString("input_type") == "search_query"
        val stats = mapOf("job_id" to project.getJSONObject("job").getString("job_id"), "input_type" to project.getString("input_type"))
        val fetch = fetch ?: return finish(id, "failed", "Video audio download failed")
        val stage = { status: String -> store.update(id) { it.getJSONObject("job").put("status", status).put("current_stage", "download") } }
        stage(if (searching) "searching" else "downloading")
        log?.write("audio_download_started", stats)
        val started = System.nanoTime()
        for (attempt in 1..retryDelays.size + 1) {
            try {
                var downloading = !searching
                val got = fetch(store.read(id)!!, store.dir(id)!!) { share ->
                    if (store.read(id)?.optBoolean("cancel_requested") != false) throw Cancelled()
                    if (!downloading) { downloading = true; stage("downloading") }
                    store.update(id) { it.put("progress", share) }
                }
                store.update(id) {
                    it.put("title", got.title).put("source_id", got.sourceId).put("source", got.file.name).put("progress", 0.0)
                        .put("disk_bytes", got.file.length())
                    it.getJSONArray("assets").put(JSONObject().put("asset_id", UUID.randomUUID().toString()).put("asset_type", "source_audio")
                        .put("stem_name", JSONObject.NULL).put("media_format", got.file.extension).put("byte_size", got.file.length()).put("available", true))
                    it.getJSONObject("job").put("status", "downloaded")
                }
                log?.write("audio_download_completed", stats + mapOf("attempt" to attempt, "seconds" to seconds(started), "bytes" to got.file.length()))
                return
            } catch (_: Cancelled) {
                finish(id, "cancelled", null)
                return
            } catch (e: Exception) {
                val failed = e as? FetchFailed ?: FetchFailed("Video audio download failed", true, e)
                log?.write("audio_download_failed", stats + mapOf("attempt" to attempt, "error" to failed.message,
                    "error_type" to (failed.cause ?: failed).javaClass.name, "exception" to (failed.cause ?: failed).stackTraceToString().take(4000)), "ERROR", failed.message!!)
                if (!failed.transient || attempt > retryDelays.size) return finish(id, "failed", failed.message)
                Thread.sleep(retryDelays[attempt - 1])
                if (store.read(id)?.optBoolean("cancel_requested") != false) return finish(id, "cancelled", null)
            }
        }
    }

    /** The next project whose quality improvement waits. */
    fun nextUpgrade(): JSONObject? = store.all().firstOrNull { it.optJSONObject("upgrade_job")?.optString("status") == "queued" }

    private fun upgrade(project: JSONObject) {
        release() // htdemucs's memory back before BS-RoFormer's
        val id = project.getString("project_id")
        val dir = store.dir(id)!!
        val work = File(dir, "work").apply { deleteRecursively(); mkdirs() }
        store.update(id) { it.put("upgrade_job", JSONObject().put("status", "running").put("progress", 0.0).put("started_at", Instant.now().toString())) }
        val source = File(dir, project.getString("source"))
        val started = System.nanoTime()
        val stats = mutableMapOf<String, Any?>("job_id" to project.getJSONObject("job").getString("job_id"), "model_name" to UPGRADE_MODEL)
        log?.write("upgrade_started", stats)
        val cancelled = { store.read(id)?.optJSONObject("upgrade_job")?.optBoolean("cancel_requested") != false }
        try {
            val stems = decoded(id, source, work, stats) { input, frames ->
                fetched(upgradeModel, stats)
                val network = masks!!()
                try {
                    WavStemSink(work, Roformer.NAMES).use { sink ->
                        Roformer(network).separate(frames, input, sink) { done ->
                            coolDown(id, stats, cancelled)
                            if (cancelled()) throw Cancelled()
                            store.update(id) { it.getJSONObject("upgrade_job").put("progress", done) }
                        }
                    }
                } finally {
                    (network as? AutoCloseable)?.close()
                }
                Roformer.NAMES.associateWith { File(work, "$it.wav") }
            }
            store(id, dir, stems, stats, UPGRADE_ORDER)
            store.update(id) { it.put("upgrade_job", JSONObject().put("status", "done").put("progress", 1.0)) } // the page reopens the project
            log?.write("upgrade_completed", done(stats, started))
        } catch (_: Cancelled) {
            store.update(id) { it.remove("upgrade_job") }
            log?.write("upgrade_cancelled", done(stats, started))
        } catch (e: Throwable) { // out of memory too: the project keeps its stems
            onError(e)
            val message = (e as? Failed)?.message ?: if (store.root.usableSpace < MIN_FREE_BYTES) DISK_FULL else "The separation failed."
            store.update(id) { it.put("upgrade_job", JSONObject().put("status", "failed").put("progress", 0.0).put("error", message)) }
            log?.write("upgrade_failed", done(stats, started) + mapOf("error_type" to e.javaClass.name,
                "exception" to e.stackTraceToString().take(4000)), "ERROR", message)
        } finally {
            work.deleteRecursively()
        }
    }

    private fun separate(id: String, source: File, work: File, stats: MutableMap<String, Any?>): Map<String, File> =
        decoded(id, source, work, stats) { input, frames ->
            fetched(model, stats)
            val building = System.nanoTime()
            val network = network ?: core().also { network = it; stats["network_seconds"] = seconds(building) }
            val separating = System.nanoTime()
            try {
                WavStemSink(work, NETWORK_ORDER).use { sink ->
                    Separator(network).separate(frames, input, sink) { done ->
                        coolDown(id, stats) { store.read(id)?.optBoolean("cancel_requested") != false }
                        val project = store.read(id)
                        if (project == null || project.optBoolean("cancel_requested")) throw Cancelled()
                        store.update(id) { it.put("progress", done) }
                    }
                }
            } catch (e: Throwable) {
                if (e !is Cancelled) release() // out of memory among others: start the next song afresh
                throw e
            } finally {
                stats["separate_seconds"] = seconds(separating)
            }
            NETWORK_ORDER.associateWith { File(work, "$it.wav") }
        }

    /** The source decoded into work/decoded.wav (deleted after [use]) and read at 44.1 kHz. */
    private fun <T> decoded(id: String, source: File, work: File, stats: MutableMap<String, Any?>, use: (audiostems.engine.Source, Int) -> T): T {
        val raw = File(work, "decoded.wav")
        val decoding = System.nanoTime()
        val rate = try {
            decode(source, raw)
        } catch (e: Exception) {
            onError(e)
            stats["error_type"] = e.javaClass.name
            stats["exception"] = e.stackTraceToString().take(4000)
            throw if (store.root.usableSpace < MIN_FREE_BYTES) Failed(DISK_FULL) else Failed("Audio could not be decoded for separation")
        }
        return WavSource(raw).use { wav ->
            val input = if (rate == RATE) wav else Resampled(wav, wav.frames, rate, RATE)
            val frames = if (input is Resampled) input.length else wav.frames
            store.update(id) { it.put("audio_seconds", frames.toDouble() / RATE) }
            stats["decode_seconds"] = seconds(decoding)
            stats["sample_rate"] = rate
            stats["audio_seconds"] = frames.toDouble() / RATE
            use(input, frames)
        }.also { raw.delete() }
    }

    // shortcut: the model's download (once, a few minutes) cannot be cancelled; check cancel_requested in it if users ask
    private fun fetched(model: ModelFile?, stats: MutableMap<String, Any?>) {
        val fetching = System.nanoTime()
        try {
            model?.ensure()
        } catch (e: java.io.IOException) {
            onError(e)
            stats["error_type"] = e.javaClass.name
            stats["exception"] = e.stackTraceToString().take(4000)
            throw Failed(when (e) {
                is ModelFile.Corrupt -> "Model weights failed the integrity check"
                is ModelFile.NoSpace -> DISK_FULL
                else -> if (store.root.usableSpace < MIN_FREE_BYTES) DISK_FULL else "Model weights could not be downloaded"
            })
        }
        stats["model_seconds"] = seconds(fetching)
    }

    private fun coolDown(id: String, stats: MutableMap<String, Any?>, cancelled: () -> Boolean) {
        if (!hot()) return
        val pausing = System.nanoTime()
        store.update(id) { it.put("paused", true) }
        log?.write("separation_paused", mapOf("job_id" to stats["job_id"], "reason" to "thermal"))
        try {
            while (hot()) {
                if (cancelled()) throw Cancelled()
                Thread.sleep(coolMillis)
            }
        } finally {
            store.update(id) { it.remove("paused") }
            stats["paused_seconds"] = (stats["paused_seconds"] as? Double ?: 0.0) + seconds(pausing)
        }
    }

    /** As the desktop's save_stems, music_start and waveform_data; the stems end as 16-bit FLAC. An upgrade's
     *  stems ([order] of six) replace the project's, whose files go after. */
    private fun store(id: String, dir: File, floats: Map<String, File>, stats: MutableMap<String, Any?>, order: List<String> = PAGE_ORDER, level: Float = 1f) {
        var at = System.nanoTime()
        fun lap(key: String) { stats[key] = seconds(at); at = System.nanoTime() } // the parts of store_seconds
        val peak = floats.values.maxOf { peak(it) }
        val gain = if (peak > 0) minOf(1f / level, 0.999f / peak) else 1f / level  // storage.save_stems
        lap("store_gain_seconds")
        val assets = order.map { name ->
            val asset = UUID.randomUUID().toString()
            val target = File(dir, "$asset.wav")
            val partial = File(dir, "$asset.wav.part")
            WavSource(floats.getValue(name)).use { source ->
                WavWriter(partial, RATE, pcm16 = true).use { out ->
                    blocks(source) { left, right, count ->
                        for (i in 0 until count) { left[i] *= gain; right[i] *= gain }
                        out.write(left, right, count)
                    }
                }
            }
            check(partial.renameTo(target))
            floats.getValue(name).delete()
            name to target
        }
        lap("store_wav_seconds")
        val start = musicStart(assets.map { it.second })
        lap("store_start_seconds")
        for ((_, wav) in assets) {
            val asset = wav.nameWithoutExtension
            val fine = waveform(wav, asset, 8192, start)
            File(dir, "$asset.8192.json").writeText(fine.toString())
            File(dir, "$asset.1024.json").writeText((coarser(fine, 1024) ?: waveform(wav, asset, 1024, start)).toString())
        }
        lap("store_peaks_seconds")
        // the stems encoded at once: each encoder uses one core, and the phone has eight
        val stored = arrayOfNulls<File>(assets.size)
        assets.mapIndexed { i, (_, wav) -> thread { stored[i] = encode?.let { flac(wav, it) } ?: wav } }.forEach { it.join() }
        lap("store_flac_seconds")
        val stems = JSONArray()
        for ((i, pair) in assets.withIndex()) {
            val file = stored[i]!!
            stems.put(JSONObject().put("asset_id", file.nameWithoutExtension).put("asset_type", "stem").put("stem_name", pair.first)
                .put("media_format", file.extension).put("byte_size", file.length()).put("available", true))
        }
        val upgrade = order != PAGE_ORDER
        val old = mutableListOf<String>()
        store.update(id) {
            val all = it.getJSONArray("assets")
            var freed = 0L
            if (upgrade) for (i in all.length() - 1 downTo 0) all.getJSONObject(i).takeIf { a -> a.getString("asset_type") == "stem" }?.let { a ->
                old += a.getString("asset_id"); freed += a.optLong("byte_size"); all.remove(i)
            }
            for (i in 0 until stems.length()) all.put(stems.get(i))
            it.put("start_seconds", start).put("disk_bytes", it.optLong("disk_bytes") - freed + stored.sumOf { file -> file!!.length() })
            it.getJSONObject("job").put("status", "completed").put("current_stage", "separation")
            if (upgrade) it.getJSONObject("job").put("separation_options", JSONObject().put("model_name", UPGRADE_MODEL))
            it.put("progress", 1.0).remove("cancel_requested")
        }
        dir.listFiles { f -> old.any { asset -> f.name.startsWith("$asset.") } }?.forEach { it.delete() }
    }

    /** The WAV as FLAC, or null (the WAV stays) when the encoder fails: a stem in the larger file beats a lost run. */
    private fun flac(wav: File, encode: (File, File) -> Unit): File? {
        val flac = File(wav.parentFile, wav.nameWithoutExtension + ".flac")
        val partial = File(flac.path + ".part")
        return try {
            encode(wav, partial)
            check(partial.renameTo(flac))
            wav.delete()
            flac
        } catch (e: Exception) {
            partial.delete()
            onError(e)
            log?.write("flac_failed", mapOf("error_type" to e.javaClass.name, "exception" to e.stackTraceToString().take(4000)), "ERROR")
            null
        }
    }

    private fun seconds(since: Long) = Math.round((System.nanoTime() - since) / 1e7) / 100.0

    /** The run's totals: speed per audio second is the figure that decides how long a song takes on this phone. */
    private fun done(stats: Map<String, Any?>, started: Long): Map<String, Any?> {
        val total = seconds(started)
        val audio = stats["audio_seconds"] as Double?
        return stats + mapOf("total_seconds" to total, "peak_memory_mb" to EventLog.peakMemoryMb(),
            "seconds_per_audio_second" to audio?.takeIf { it > 0 }?.let { Math.round(total / it * 100) / 100.0 })
    }

    private fun finish(id: String, status: String, error: String?) {
        store.update(id) {
            it.getJSONObject("job").put("status", status).put("error_summary", error ?: JSONObject.NULL)
            it.put("progress", 0.0).remove("cancel_requested")
        }
    }

    private fun blocks(source: WavSource, each: (FloatArray, FloatArray, Int) -> Unit) {
        val left = FloatArray(BLOCK)
        val right = FloatArray(BLOCK)
        for (start in 0 until source.frames step BLOCK) {
            val count = minOf(BLOCK, source.frames - start)
            source.read(start, count, left, right, 0)
            each(left, right, count)
        }
    }

    private fun peak(file: File): Float = WavSource(file).use { source ->
        var peak = 0f
        blocks(source) { left, right, count -> for (i in 0 until count) peak = maxOf(peak, abs(left[i]), abs(right[i])) }
        peak
    }

    companion object {
        const val RATE = 44100
        private const val BLOCK = 65536
        private const val MIN_FREE_BYTES = 200L * 1024 * 1024
        private const val DISK_FULL = "Not enough disk space. Free some space and start the separation again."
        private val NETWORK_ORDER = listOf("drums", "bass", "other", "vocals") // htdemucs's sources
        private val PAGE_ORDER = listOf("vocals", "drums", "bass", "other") // as the desktop lists them
        private val UPGRADE_ORDER = listOf("vocals", "drums", "bass", "guitar", "piano", "other")
        private const val UPGRADE_MODEL = LocalApi.UPGRADE_MODEL

        /** storage.music_start: the first sample above -50 dB in any stem (within 120 s), less 20 ms. */
        fun musicStart(files: List<File>): Double {
            val threshold = 10.0.pow(-50.0 / 20).toFloat()
            var first = Int.MAX_VALUE
            for (file in files) WavSource(file).use { source ->
                val left = FloatArray(BLOCK)
                val right = FloatArray(BLOCK)
                var at = 0
                val stop = minOf(source.frames, 120 * RATE, first)
                while (at < stop) {
                    val count = minOf(BLOCK, stop - at)
                    source.read(at, count, left, right, 0)
                    val loud = (0 until count).firstOrNull { abs(left[it]) > threshold || abs(right[it]) > threshold }
                    if (loud != null) { first = minOf(first, at + loud); break }
                    at += count
                }
            }
            return if (first == Int.MAX_VALUE) 0.0 else maxOf(0.0, first.toDouble() / RATE - 0.02)
        }

        /** The [points] peaks taken from [fine]'s, which hold a whole multiple of them (null when they do not): bucket
         *  b of n parts is exactly buckets 8b..8b+7 of 8n parts, so the file need not be read again. */
        fun coarser(fine: JSONObject, points: Int): JSONObject? {
            val levels = fine.getJSONArray("levels")
            if (levels.length() % points != 0 || levels.length() < points) return null
            val group = levels.length() / points
            val coarse = JSONArray((0 until points).map { b -> (0 until group).maxOf { levels.getDouble(b * group + it) } })
            return JSONObject(fine.toString()).put("levels", coarse)
        }

        /** api.waveform_data: the peak of each of [points] equal parts from [start] seconds on. */
        fun waveform(file: File, asset: String, points: Int, start: Double): JSONObject = WavSource(file).use { source ->
            val from = minOf(source.frames, (start * source.rate).toInt())
            val frames = source.frames - from
            val buckets = minOf(points, frames)
            val peaks = DoubleArray(buckets)
            val left = FloatArray(BLOCK)
            val right = FloatArray(BLOCK)
            var at = 0
            while (at < frames) {
                val count = minOf(BLOCK, frames - at)
                source.read(from + at, count, left, right, 0)
                for (i in 0 until count) {
                    // the bucket b whose range [b·frames/buckets, (b+1)·frames/buckets) holds this frame
                    val b = (((at + i + 1).toLong() * buckets + frames - 1) / frames - 1).toInt()
                    peaks[b] = maxOf(peaks[b], minOf(1.0, maxOf(abs(left[i]), abs(right[i])).toDouble()))
                }
                at += count
            }
            JSONObject().put("asset_id", asset).put("sample_rate", source.rate).put("channels", 2).put("frame_count", frames)
                .put("duration_seconds", frames.toDouble() / source.rate).put("start_seconds", start).put("levels", JSONArray(peaks))
        }
    }
}
