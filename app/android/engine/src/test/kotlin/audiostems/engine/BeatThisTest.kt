package audiostems.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BeatThisTest {
    @Test
    fun `chunks of 1500 frames with 6-frame borders, earlier chunks kept, as split_predict_aggregate`() {
        val frames = 3000
        val seen = mutableListOf<Int>()
        // each chunk answers its own first frame's index, so the result shows which chunk each frame came from
        val (beat, _) = BeatThis.logits(FloatArray(frames * BeatThis.MELS)) { chunk ->
            seen += chunk.size / BeatThis.MELS
            val tag = seen.size.toFloat()
            FloatArray(chunk.size / BeatThis.MELS) { tag } to FloatArray(chunk.size / BeatThis.MELS)
        }
        assertEquals(listOf(1500, 1500, 1500), seen) // starts -6, 1482 and 1506: run last to first
        assertEquals(3f, beat[0]); assertEquals(3f, beat[1487]); assertEquals(2f, beat[1488]); assertEquals(2f, beat[2975]); assertEquals(1f, beat[2976])
        assertEquals(listOf(0.1, 0.5, 1.03), BeatThis.peaks(FloatArray(60).also { it[5] = 1f; it[25] = 2f; it[51] = 3f; it[52] = 3f }).map { Math.round(it * 1000) / 1000.0 })
    }

    @Test
    fun `mel frames and logits match beat_this's own`() {
        val dir = System.getenv("AUDIO_STEMS_ANDROID_MODELS") ?: return println("skipped: AUDIO_STEMS_ANDROID_MODELS unset")
        val check = JSONObject(File(dir, "beat_this_check.json").readText())
        // export_beat_this.test_signal: clicks at 120 BPM, louder on every fourth, over a quiet chord
        val rate = BeatThis.RATE
        val signal = FloatArray(rate * 40) { n ->
            val t = n.toDouble() / rate
            val since = (n % (rate / 2)).toDouble() / rate
            val strength = if ((n / (rate / 2)) % 4 == 0) 1.0 else 0.5
            (0.1 * (sin(2 * PI * 220.0 * t) + sin(2 * PI * 277.18 * t) + sin(2 * PI * 329.63 * t)) + strength * exp(-since * 60) * sin(2 * PI * 1000.0 * t)).toFloat()
        }
        val mel = BeatThis.mel(signal)
        val expected = check.getJSONArray("mel")
        assertEquals(expected.length() * BeatThis.MELS, mel.size)
        var worst = 0.0
        for (f in 0 until expected.length()) expected.getJSONArray(f).let { row -> for (m in 0 until BeatThis.MELS) worst = maxOf(worst, abs(row.getDouble(m) - mel[f * BeatThis.MELS + m])) }
        println("mel: largest difference %.5f".format(worst))
        assertTrue(worst < 1e-3)
        BeatThis(File(dir, "beat_this.onnx").readBytes()).use { model ->
            val started = System.nanoTime()
            val (beat, downbeat) = model.logits(signal)
            println("40 s of beats in %.1f s on this computer".format((System.nanoTime() - started) / 1e9))
            fun largest(found: FloatArray, want: JSONArray) = found.indices.maxOf { abs(found[it] - want.getDouble(it)) }
            val errors = largest(beat, check.getJSONArray("beat")) to largest(downbeat, check.getJSONArray("downbeat"))
            println("logits: largest difference $errors")
            assertTrue(errors.first < 0.05 && errors.second < 0.05)
            assertEquals(81, BeatThis.peaks(beat).size) // a beat every half second from 0 to 40 s, as Postprocessor finds
        }
    }
}
