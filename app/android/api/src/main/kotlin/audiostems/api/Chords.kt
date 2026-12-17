package audiostems.api

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The desktop's chords.py (version 22) in Kotlin: a chroma per beat (or per half second) matched against the 24 major
 * and minor triads, with a Viterbi pass that prefers keeping a chord to changing it. A 44.1 kHz signal is halved to the
 * desktop's 22.05 kHz first.
 */
object Chords {
    const val ALGORITHM = 2
    private val NAMES = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val LABELS = NAMES + NAMES.map { "${it}m" } + "" // "" = no chord
    private const val CHANGE = 0.12
    private const val QUIET = 0.08
    private const val RATE = 22050
    private const val HOP = 2048
    private const val CYCLES = 34
    private val NOTES = 28 until 84 // E1, the bass guitar's lowest, to B5

    private val templates = listOf(4, 3).flatMap { third -> // major, then minor
        (0 until 12).map { root ->
            DoubleArray(12).also { row ->
                row[root] = 1.0; row[(root + third) % 12] = 0.8; row[(root + 7) % 12] = 0.9
                val norm = sqrt(row.sumOf { it * it })
                for (i in 0 until 12) row[i] /= norm
            }
        }
    }

    /** [{start, end, chord}] in the signal's time (seconds); spans without a chord are left out. */
    fun detect(signal: FloatArray, beats: List<Double> = emptyList(), rate: Int = 44100): List<Triple<Double, Double, String>> {
        require(rate == RATE || rate == 2 * RATE) { "rate must be 22050 or 44100" }
        // the mean of two samples: what it folds back from over 20 kHz is far too quiet to matter here
        val (times, values) = chroma(if (rate == RATE) signal else FloatArray(signal.size / 2) { (signal[2 * it] + signal[2 * it + 1]) / 2 })
        val endTime = signal.size.toDouble() / rate
        val inside = beats.filter { it >= 0 && it < endTime }
        val raw = if (inside.size >= 8) inside + endTime else generateSequence(0.0) { it + 0.5 }.takeWhile { it < endTime + 0.5 }.toList()
        val edges = (listOf(0.0) + raw).map { it.coerceIn(0.0, endTime) }.distinct().sorted()
        if (edges.size < 2) return emptyList()
        val count = edges.size - 1
        val segments = Array(count) { DoubleArray(12) }
        for ((f, time) in times.withIndex()) {
            var which = edges.binarySearch(time).let { if (it >= 0) it else -it - 2 } // searchsorted(right) - 1
            which = which.coerceIn(0, count - 1)
            for (c in 0 until 12) segments[which][c] += values[f][c]
        }
        val energy = DoubleArray(count) { s -> sqrt(segments[s].sumOf { it * it }) }
        val sounding = energy.filter { it > 0 }.sorted()
        val median = if (sounding.isEmpty()) 0.0 else if (sounding.size % 2 == 1) sounding[sounding.size / 2]
            else (sounding[sounding.size / 2 - 1] + sounding[sounding.size / 2]) / 2
        val floor = QUIET * maxOf(median, 1e-9)
        val scores = Array(count) { s ->
            DoubleArray(25).also { row ->
                if (energy[s] > floor) {
                    for (k in 0 until 24) row[k] = (0 until 12).sumOf { segments[s][it] / maxOf(energy[s], 1e-9) * templates[k][it] }
                    row[24] = 0.3
                } else row[24] = 1.0
            }
        }
        var best = scores[0].copyOf()
        val back = Array(count) { IntArray(25) }
        for (i in 1 until count) {
            val top = best.indices.maxBy { best[it] } // argmax: the first of equals, as numpy
            val move = best[top] - CHANGE
            back[i] = IntArray(25) { if (best[it] >= move) it else top }
            best = DoubleArray(25) { maxOf(best[it], move) + scores[i][it] }
        }
        val path = IntArray(count)
        path[count - 1] = best.indices.maxBy { best[it] }
        for (i in count - 1 downTo 1) path[i - 1] = back[i][path[i]]
        val found = mutableListOf<Triple<Double, Double, String>>()
        for (i in 0 until count) {
            val start = round3(edges[i])
            val end = round3(edges[i + 1])
            val last = found.lastOrNull()
            if (last != null && last.third == LABELS[path[i]] && last.second == start) found[found.size - 1] = last.copy(second = end)
            else found.add(Triple(start, end, LABELS[path[i]]))
        }
        return found.filter { it.third.isNotEmpty() }
    }

    private fun round3(value: Double) = Math.round(value * 1000) / 1000.0

    private fun hertz(note: Int) = 440 * 2.0.pow((note - 69) / 12.0)

    /** Frame centre times and a 12-bin chroma per frame (pitch classes from C), as chords.chroma: every note through a
     *  window of CYCLES of its own periods. */
    private fun chroma(signal: FloatArray): Pair<DoubleArray, Array<DoubleArray>> {
        val count = 1 + signal.size / HOP
        val values = Array(count) { DoubleArray(12) }
        for (note in NOTES) {
            val size = Math.rint(CYCLES * RATE / hertz(note)).toInt()
            val window = DoubleArray(size) { 0.5 - 0.5 * cos(2 * PI * it / (size - 1)) } // np.hanning
            val sum = window.sum()
            val turn = 2 * PI * hertz(note) / RATE
            val real = FloatArray(size) { (window[it] / sum * cos(turn * it)).toFloat() }
            val imaginary = FloatArray(size) { (window[it] / sum * sin(turn * it)).toFloat() }
            for (f in 0 until count) {
                val at = f * HOP - size / 2
                var re = 0f
                var im = 0f
                for (i in maxOf(0, -at) until minOf(size, signal.size - at)) {
                    re += signal[at + i] * real[i]
                    im += signal[at + i] * imaginary[i]
                }
                values[f][note % 12] += sqrt(sqrt((re * re + im * im).toDouble()) * sqrt(size.toDouble()))
            }
        }
        return DoubleArray(count) { (it * HOP).toDouble() / RATE } to values
    }
}
