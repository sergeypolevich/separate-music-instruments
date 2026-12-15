package audiostems.engine

import ai.onnxruntime.OnnxTensor
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoformerTest {
    // A mask of 1 + 0j for every stem: each stem is the song itself.
    private val unit: (FloatArray) -> FloatArray = { FloatArray(Roformer.STEMS * Roformer.FRAMES * Roformer.FEATURES) { i -> if (i % 2 == 0) 1f else 0f } }

    @Test
    fun `windows start every 1 over 1_1 of a window and the last ends with the song, as audio-separator's`() {
        assertEquals(listOf(0, 372363, 472400), Roformer.starts(882000))
        assertEquals(listOf(0), Roformer.starts(Roformer.CHUNK))
        assertEquals(0f, Roformer.WEIGHTS[0]); assertEquals(1f, Roformer.WEIGHTS[Roformer.CHUNK / 2])
    }

    @Test
    fun `the inverse of the spectrum under a unit mask gives the window back`() {
        val (left, right) = testSignal(Roformer.CHUNK)
        val out = Array(Roformer.STEMS) { Array(2) { FloatArray(Roformer.CHUNK) } }
        val roformer = Roformer(unit)
        val features = roformer.spec(left, right)
        roformer.ispec(features, unit(features), out)
        val worst = (0 until Roformer.CHUNK).maxOf { maxOf(abs(out[5][0][it] - left[it]), abs(out[0][1][it] - right[it])) }
        assertTrue(worst < 1e-4, "largest difference $worst")
    }

    @Test
    fun `windows joined over a song and a song under one window give it back, at its own level`() {
        for (frames in listOf(882000, 100000)) {
            val (left, right) = testSignal(frames)
            val sink = ArraySink(frames, Roformer.STEMS)
            val seen = mutableListOf<Double>()
            Roformer(unit).separate(frames, ArraySource(left, right), sink) { seen += it }
            assertEquals(frames, sink.written)
            assertEquals(1.0, seen.last())
            // the Tukey weights are 0 at the song's first and last sample, where the desktop's join gives 0 too
            val worst = (1 until frames - 1).maxOf { maxOf(abs(sink.stems[2][0][it] - left[it]), abs(sink.stems[4][1][it] - right[it])) }
            assertTrue(worst < 1e-3, "$frames frames: largest difference $worst")
        }
    }

    @Test
    fun `the spectrum and a 20 s separation match the exported model's`() {
        val dir = System.getenv("AUDIO_STEMS_ANDROID_MODELS") ?: return println("skipped: AUDIO_STEMS_ANDROID_MODELS unset")
        val check = JSONObject(File(dir, "bs_roformer_check.json").readText())
        val (left, right) = testSignal(Roformer.CHUNK)
        val probe = Roformer(unit).spec(left, right)
        assertEquals(check.getDouble("spec_sum"), probe.sumOf { abs(it).toDouble() }, check.getDouble("spec_sum") * 1e-5)
        for (p in 0 until check.getJSONArray("spec_points").length()) check.getJSONArray("spec_points").getJSONArray(p).let {
            assertEquals(it.getDouble(2), probe[it.getInt(0) * Roformer.FEATURES + it.getInt(1)].toDouble(), 1e-2)
        }
        // the network as the app builds it: the graph and recipes of its assets, the constants from the checkpoint
        val assets = File("../app/src/main/assets")
        val cache = File.createTempFile("bs_roformer", ".f32").apply { delete(); deleteOnExit() }
        val weights = Weights.fromCheckpoint(File(System.getenv("AUDIO_STEMS_ROFORMER_CKPT") ?: File(dir, "BS-Roformer-SW.ckpt").path),
            JSONObject(File(assets, "bs_roformer_weights.json").readText()), cache)
        OrtMasks(File(assets, "bs_roformer_graph.onnx").readBytes(), weights).use { masks ->
            val frames = 882000
            val (l, r) = testSignal(frames)
            val sink = ArraySink(frames, Roformer.STEMS)
            val started = System.nanoTime()
            Roformer(masks).separate(frames, ArraySource(l, r), sink)
            println("20 s separated in %.1f s on this computer".format((System.nanoTime() - started) / 1e9))
            val expected = check.getJSONObject("separation_20s")
            val sums = (0 until Roformer.STEMS).map { s -> (0 until 2).sumOf { c -> sink.stems[s][c].sumOf { abs(it).toDouble() } } }
            println("sums $sums")
            // float32 rounding is magnified in near-silent stems (RMSNorm of empty bands): measured against the loudest
            for (s in 0 until Roformer.STEMS) assertEquals(expected.getJSONArray("sum_abs").getDouble(s), sums[s], maxOf(sums[s] * 1e-3, sums.max() * 1e-5))
            for (p in 0 until expected.getJSONArray("points").length()) expected.getJSONArray("points").getJSONArray(p).let {
                assertEquals(it.getDouble(3), sink.stems[it.getInt(0)][it.getInt(1)][it.getInt(2)].toDouble(), 2e-3)
            }
        }
    }
}
