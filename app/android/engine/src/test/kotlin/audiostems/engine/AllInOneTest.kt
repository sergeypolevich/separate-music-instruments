package audiostems.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AllInOneTest {
    private fun labels(frames: Int, label: (Int) -> Int) = Array(frames) { t -> DoubleArray(10) { if (it == label(t)) 0.9 else 0.01 } }

    @Test
    fun `boundaries at the peaks, start and end joined to their neighbours, equal labels merged`() {
        val boundary = DoubleArray(6000).also { it[1000] = 0.9; it[3000] = 0.8; it[4500] = 0.7; it[5900] = 0.9 }
        // start, verse, verse, chorus, end
        val found = AllInOne.parts(boundary, labels(6000) { t -> when { t < 1000 -> 0; t < 4500 -> 8; t < 5900 -> 9; else -> 1 } })
        assertEquals(listOf(Triple(0.0, 45.0, "verse"), Triple(45.0, 60.0, "chorus")), found)
        assertEquals(emptyList(), AllInOne.parts(DoubleArray(0), emptyArray()))
    }

    @Test
    fun `spectrogram, logits and sections match the desktop's`() {
        val dir = System.getenv("AUDIO_STEMS_ANDROID_MODELS") ?: return println("skipped: AUDIO_STEMS_ANDROID_MODELS unset")
        val check = JSONObject(File(dir, "sections_check.json").readText())
        fun rows(name: String) = check.getJSONArray(name).let { a -> Array(a.length()) { t -> a.getJSONArray(t).let { r -> DoubleArray(r.length(), r::getDouble) } } }
        fun parts(name: String) = check.getJSONArray(name).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { p -> Triple(p.getDouble("start"), p.getDouble("end"), p.getString("label")) } } }
        fun rounded(found: List<Triple<Double, Double, String>>) = found.map { (a, z, label) -> Triple(Math.round(a * 100) / 100.0, Math.round(z * 100) / 100.0, label) }

        val boundary = check.getJSONArray("boundary").let { a -> DoubleArray(a.length(), a::getDouble) }
        assertEquals(parts("parts"), rounded(AllInOne.parts(boundary, rows("labels"))))

        // export_sections.stems: bass, drums, other and vocals made of the test signal
        val (left, right) = testSignal(44100 * 60)
        val stems = listOf(left, right, FloatArray(left.size) { 0.5f * left[it] }, FloatArray(right.size) { 0.3f * right[it] })
        val spect = stems.map(AllInOne::spectrogram)
        val frames = spect[0].size / AllInOne.BANDS
        val expected = rows("spectrogram")
        var worst = 0.0
        for (t in expected.indices) for (b in 0 until AllInOne.BANDS) worst = maxOf(worst, abs(expected[t][b] - spect[0][t * AllInOne.BANDS + b]))
        println("spectrogram: largest difference %.5f".format(worst))
        assertTrue(worst < 1e-3)

        val started = System.nanoTime()
        val logits = AllInOne.logits(FloatArray(4 * frames * AllInOne.BANDS).also { all -> spect.forEachIndexed { i, s -> s.copyInto(all, i * s.size) } },
            frames, AllInOne.MODELS.map { name -> { File(dir, name).readBytes() } })
        println("60 s of sections in %.1f s on this computer".format((System.nanoTime() - started) / 1e9))
        val want = rows("logits")
        val error = want.indices.maxOf { t -> want[t].indices.maxOf { abs(want[t][it] - logits[t * 13 + it]) } }
        println("logits: largest difference $error")
        assertTrue(error < 0.01)
        assertEquals(parts("sections"), rounded(AllInOne.sections(logits)))
    }
}
