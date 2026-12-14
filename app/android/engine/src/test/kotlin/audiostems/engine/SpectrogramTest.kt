package audiostems.engine

import audiostems.engine.Spectrogram.BINS
import audiostems.engine.Spectrogram.FRAMES
import audiostems.engine.Spectrogram.SEGMENT
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** The numbers tools/android_models/export_htdemucs.py wrote from its numpy reference. */
object Fixtures {
    private val text = Fixtures::class.java.getResource("/htdemucs_fixtures.json")!!.readText()
    private val number = """-?\d+(?:\.\d+)?(?:[eE][-+]?\d+)?"""

    private fun rows(key: String): List<List<Double>> {
        val block = Regex(""""$key":\s*\[(.*?)\]\s*\]""", RegexOption.DOT_MATCHES_ALL).find(text)!!.groupValues[1] + "]"
        return Regex("""\[([^\[\]]*)\]""").findAll(block).map { row ->
            Regex(number).findAll(row.groupValues[1]).map { it.value.toDouble() }.toList()
        }.toList()
    }

    val specSum = Regex(""""spec_sum":\s*($number)""").find(text)!!.groupValues[1].toDouble()
    val specPoints = rows("spec_points")
    val ispecPoints = rows("ispec_points")
    val separationPoints = rows("points")
    val separationSums = Regex(""""sum_abs":\s*\[([^\]]*)\]""").find(text)!!.groupValues[1]
        .split(",").map { it.trim().toDouble() }
}

fun close(actual: Double, expected: Double, tolerance: Double) = abs(actual - expected) <= tolerance * maxOf(1.0, abs(expected))

class SpectrogramTest {
    @Test
    fun `the spectrogram equals the numpy reference`() {
        val (left, right) = testSignal(SEGMENT)
        val spec = Spectrogram.spec(left, right)
        for ((c, f, t, value) in Fixtures.specPoints) {
            val actual = spec[(c.toInt() * BINS + f.toInt()) * FRAMES + t.toInt()].toDouble()
            assertTrue(close(actual, value, 1e-4), "spec[$c, $f, $t] = $actual, numpy $value")
        }
        val sum = spec.sumOf { abs(it).toDouble() }
        assertTrue(close(sum, Fixtures.specSum, 1e-5), "sum $sum, numpy ${Fixtures.specSum}")
    }

    @Test
    fun `the inverse equals the numpy reference and gives the signal back away from the edges`() {
        // The model drops two frames at each edge, so the first and last ~3000 samples do not come back.
        val (left, right) = testSignal(SEGMENT)
        val back = arrayOf(FloatArray(SEGMENT), FloatArray(SEGMENT))
        Spectrogram.ispec(Spectrogram.spec(left, right), 0, back[0], back[1])
        for ((c, i, value) in Fixtures.ispecPoints) {
            val actual = back[c.toInt()][i.toInt()].toDouble()
            assertTrue(close(actual, value, 1e-4), "ispec[$c, $i] = $actual, numpy $value")
        }
        val error = (3072 until SEGMENT - 3072).maxOf { maxOf(abs(back[0][it] - left[it]), abs(back[1][it] - right[it])) }
        assertTrue(error < 1e-5, "largest difference inside $error")
    }
}
