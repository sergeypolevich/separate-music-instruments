package audiostems.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ResampledTest {
    private fun signal(frames: Int, f: (Int) -> Double) = FloatArray(frames) { f(it).toFloat() }

    private fun source(samples: FloatArray) = Source { start, count, left, right, into ->
        for (i in 0 until count) { left[into + i] = samples[start + i]; right[into + i] = -samples[start + i] }
    }

    private fun all(resampled: Resampled, piece: Int = 1000): FloatArray {
        val out = FloatArray(resampled.length)
        val right = FloatArray(resampled.length)
        for (start in 0 until resampled.length step piece) {
            resampled.read(start, minOf(piece, resampled.length - start), out, right, start)
        }
        for (i in out.indices) assertEquals(-out[i], right[i], 1e-6f)
        return out
    }

    @Test
    fun `equals julius resample_frac, as Demucs loads a song`() {
        val x = signal(3000) { 0.5 * sin(2 * PI * 440 * it / 48000) + 0.3 * sin(2 * PI * 5000 * it / 48000 + 1) + 0.1 * sin(2 * PI * 21000 * it / 48000) }
        // julius.resample_frac(x, 48000, 44100) and (x, 22050, 44100) at samples 0, 1, 7, 500, 1234, the last two
        val cases = mapOf(48000 to (2756 to floatArrayOf(0.3016566f, 0.2999371f, 0.1548663f, -0.257033f, 0.5599204f, 0.2859969f, -0.0580894f)),
            22050 to (6000 to floatArrayOf(0.2710474f, 0.3560094f, 0.0477067f, 0.839717f, -0.3256605f, -0.0468505f, -0.0092263f)))
        for ((rate, expected) in cases) {
            val y = all(Resampled(source(x), x.size, rate), piece = 777)
            assertEquals(expected.first, y.size)
            for ((k, at) in listOf(0, 1, 7, 500, 1234, y.size - 2, y.size - 1).withIndex()) assertEquals(expected.second[k], y[at], 1e-5f, "$rate at $at")
        }
    }

    @Test
    fun `a tone keeps its shape, one above the new Nyquist frequency is gone, a constant stays`() {
        val frames = 48000
        val tone = all(Resampled(source(signal(frames) { sin(2 * PI * 1000 * it / 48000) }), frames, 48000))
        assertEquals(44100, tone.size)
        for (i in 1000 until 43000) assertEquals(sin(2 * PI * 1000 * i / 44100).toFloat(), tone[i], 1e-3f)
        val high = all(Resampled(source(signal(frames) { sin(2 * PI * 23000 * it / 48000) }), frames, 48000))
        val rms = sqrt((1000 until 43000).sumOf { high[it].toDouble() * high[it] } / 42000)
        assertTrue(rms < 0.01, "23 kHz left at rms $rms")
        val flat = all(Resampled(source(signal(5000) { 0.25 }), 5000, 32000))
        assertTrue(flat.all { abs(it - 0.25f) < 1e-5f })
    }
}
