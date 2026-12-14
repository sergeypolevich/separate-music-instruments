package audiostems.app

import android.app.Activity
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import audiostems.engine.Resampled
import audiostems.engine.Source
import audiostems.engine.WavWriter
import audiostems.engine.OrtCore
import audiostems.engine.Separator
import audiostems.engine.WavSource
import audiostems.engine.WavStemSink
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.concurrent.thread

/**
 * Stage 0 (docs/ANDROID.md): separates a song on the phone and reports time, peak memory and heat.
 *
 * Put `htdemucs_core.onnx` (and optionally `song.wav`, stereo 44.1 kHz) into the app's files folder:
 *   adb push htdemucs_core.onnx /sdcard/Android/data/io.github.sergeypolevich.audiostems/files/
 * Run from the buttons or by adb, e.g. with XNNPACK on 4 threads:
 *   adb shell am start -n io.github.sergeypolevich.audiostems/audiostems.app.BenchActivity --es input song.wav --es ep xnnpack --ei threads 4
 * The stems go to `stems/`, the report to `bench.txt` and to logcat (tag AudioStems).
 * `--es decode <file>` decodes a file of the files folder to `decoded.wav` at 44.1 kHz instead.
 * `--es flac <file>` encodes a 16-bit WAV of the files folder (WavWriter's header) to `<file>.flac` instead.
 */
class BenchActivity : Activity() {
    private lateinit var log: TextView
    private val files by lazy { getExternalFilesDir(null)!! }
    @Volatile private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        log = TextView(this).apply { setTextIsSelectable(true); setPadding(24, 24, 24, 24) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((label, input) in listOf("Test signal, 60 s" to "", "song.wav" to "song.wav")) {
            column.addView(Button(this).apply { text = label; setOnClickListener { start(input, "cpu", 0) } })
        }
        column.addView(log)
        setContentView(ScrollView(this).apply { addView(column) })
        say("Files: $files")
        intent.getStringExtra("decode")?.let { name -> thread(name = "decode") { try { decodeOnly(name) } catch (e: Throwable) { say("FAILED: $e") } } }
        intent.getStringExtra("flac")?.let { name -> thread(name = "flac") {
            try { val t = System.nanoTime(); encodeFlac(File(files, name), File(files, "$name.flac")); say("flac done: $name.flac in %.2f s".format((System.nanoTime() - t) / 1e9)) } catch (e: Throwable) { say("FAILED: $e") }
        } }
        intent.getStringExtra("ep")?.let { ep ->
            start(intent.getStringExtra("input") ?: "", ep, intent.getIntExtra("threads", 0))
        }
    }

    /** Three tones and a 2 Hz pulse: the network's cost does not depend on what it hears. */
    private val tones = Source { start, count, left, right, into ->
        for (i in 0 until count) {
            val t = (start + i) / 44100.0
            val v = (0.3 * sin(2 * PI * 110 * t) + 0.2 * sin(2 * PI * 440 * t) + 0.1 * sin(2 * PI * 1320 * t) * sin(2 * PI * 2 * t)).toFloat()
            left[into + i] = v
            right[into + i] = 0.8f * v
        }
    }

    private fun decodeOnly(name: String) {
        val started = System.nanoTime()
        val raw = File(files, "decoded.raw.wav")
        val rate = decode(File(files, name), raw)
        say("decoding took %.1f s".format((System.nanoTime() - started) / 1e9))
        WavSource(raw).use { wav ->
            val source = if (rate == 44100) wav else Resampled(wav, wav.frames, rate)
            val frames = if (source is Resampled) source.length else wav.frames
            WavWriter(File(files, "decoded.wav")).use { out ->
                val left = FloatArray(44100); val right = FloatArray(44100)
                for (start in 0 until frames step 44100) {
                    val count = minOf(44100, frames - start)
                    source.read(start, count, left, right, 0)
                    out.write(left, right, count)
                }
            }
            say("decoded $name: $rate Hz, ${wav.frames} frames -> $frames at 44.1 kHz in %.1f s".format((System.nanoTime() - started) / 1e9))
        }
        raw.delete()
    }

    private fun say(line: String) {
        Log.i("AudioStems", line)
        runOnUiThread { log.append(line + "\n") }
        File(files, "bench.txt").appendText(line + "\n")
    }

    private fun start(input: String, ep: String, threads: Int) {
        if (running) return
        running = true
        thread(name = "bench") {
            try {
                bench(input, ep, threads)
            } catch (e: Throwable) {
                say("FAILED: $e")
                Log.e("AudioStems", "bench failed", e)
            } finally {
                running = false
            }
        }
    }

    private fun bench(input: String, ep: String, threads: Int) {
        val power = getSystemService(PowerManager::class.java)
        say("--- ${input.ifEmpty { "test signal 60 s" }}, $ep, threads ${if (threads > 0) threads else "default"}; " +
            "thermal ${power.currentThermalStatus}, PSS ${Debug.getPss() / 1024} MB")
        val options = OrtCore.options().apply {
            if (threads > 0) setIntraOpNumThreads(threads)
            when (ep) {
                "xnnpack" -> addXnnpack(mapOf("intra_op_num_threads" to (if (threads > 0) threads else 4).toString()))
                "nnapi" -> addNnapi()
            }
        }
        var peak = 0L
        val watcher = thread(name = "memory") {
            while (!Thread.currentThread().isInterrupted) {
                peak = maxOf(peak, Debug.getPss())
                try { Thread.sleep(500) } catch (_: InterruptedException) { break }
            }
        }
        val loading = System.nanoTime()
        OrtCore(File(files, "htdemucs_core.onnx"), options).use { core ->
            say("model loaded in %.1f s".format((System.nanoTime() - loading) / 1e9))
            val wav = input.takeIf { it.isNotEmpty() }?.let { WavSource(File(files, it)) }
            val source = wav ?: tones
            val frames = wav?.frames ?: (60 * 44100)
            require(wav == null || wav.rate == 44100) { "song.wav must be 44.1 kHz, it is ${wav?.rate}" }
            val out = File(files, "stems").apply { mkdirs() }
            val started = System.nanoTime()
            WavStemSink(out, listOf("drums", "bass", "other", "vocals")).use { sink ->
                Separator(core).separate(frames, source, sink) { done ->
                    say("%.0f%%, %.0f s, thermal %d".format(done * 100, (System.nanoTime() - started) / 1e9, power.currentThermalStatus))
                }
            }
            wav?.close()
            val seconds = (System.nanoTime() - started) / 1e9
            val audio = frames / 44100.0
            watcher.interrupt()
            say("done: %.0f s of audio in %.0f s (%.2f s per audio second), network %.0f s, peak PSS %d MB, thermal %d"
                .format(audio, seconds, seconds / audio, core.nanos / 1e9, peak / 1024, power.currentThermalStatus))
        }
    }
}
