package audiostems.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import audiostems.engine.Spectrogram.BINS
import audiostems.engine.Spectrogram.FRAMES
import audiostems.engine.Spectrogram.SEGMENT
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SeparatorTest {
    private val frames = 20 * 44100 // three full segments and a short last one

    @Test
    fun `segments are joined back into the whole song`() {
        // A network whose time branch gives every source a quarter of the mix: each stem must be a quarter of the
        // song around its mean, wherever the segments overlap or end.
        val quarter = Core { spec, mix ->
            FloatArray(4 * spec.size) to FloatArray(4 * mix.size) { mix[it % mix.size] * 0.25f }
        }
        val (left, right) = testSignal(frames)
        val sink = ArraySink(frames)
        val progress = mutableListOf<Double>()
        Separator(quarter).separate(frames, ArraySource(left, right), sink) { progress += it }

        assertEquals(frames, sink.written)
        assertEquals(listOf(0.25, 0.5, 0.75, 1.0), progress)
        val mean = (0 until frames).sumOf { (left[it] + right[it]) / 2.0 } / frames
        var error = 0.0
        for (s in 0 until 4) for ((c, x) in listOf(left, right).withIndex()) for (i in 0 until frames) {
            error = maxOf(error, abs(sink.stems[s][c][i] - (0.25 * (x[i] - mean) + mean)))
        }
        assertTrue(error < 1e-5, "largest difference $error")
    }

    @Test
    fun `the exported model separates like Demucs`() {
        val dir = System.getenv("AUDIO_STEMS_ANDROID_MODELS") ?: return println("skipped: AUDIO_STEMS_ANDROID_MODELS unset")
        val environment = OrtEnvironment.getEnvironment()
        environment.createSession(File(dir, "htdemucs_core.onnx").path).use { session ->
            val core = Core { spec, mix ->
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(spec), longArrayOf(1, 4, BINS.toLong(), FRAMES.toLong())).use { s ->
                    OnnxTensor.createTensor(environment, FloatBuffer.wrap(mix), longArrayOf(1, 2, SEGMENT.toLong())).use { m ->
                        session.run(mapOf("spec" to s, "mix" to m)).use { result ->
                            fun flat(i: Int) = (result.get(i) as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                            flat(0) to flat(1)
                        }
                    }
                }
            }
            val (left, right) = testSignal(frames)
            val sink = ArraySink(frames)
            val started = System.nanoTime()
            Separator(core).separate(frames, ArraySource(left, right), sink)
            println("20 s separated in %.1f s on this computer".format((System.nanoTime() - started) / 1e9))

            for ((s, c, i, value) in Fixtures.separationPoints) {
                val actual = sink.stems[s.toInt()][c.toInt()][i.toInt()].toDouble()
                assertTrue(abs(actual - value) < 2e-3, "stem $s channel $c at $i: $actual, Python $value")
            }
            for ((s, expected) in Fixtures.separationSums.withIndex()) {
                val sum = sink.stems[s].sumOf { channel -> channel.sumOf { abs(it).toDouble() } }
                // Per sample, as the vocal stem of this signal is nearly silent.
                assertTrue(abs(sum - expected) / (2 * frames) < 1e-5, "stem $s: sum $sum, Python $expected")
            }
        }
    }
}
