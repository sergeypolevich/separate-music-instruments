package audiostems.api

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The desktop's chords.py (version 22) in Kotlin: a chroma per beat (or per half second) matched against the 24 major
 * and minor triads, with a Viterbi pass that prefers keeping a chord to changing it. At 44.1 kHz the frames are twice
 * as long in samples as the desktop's at 22.05 kHz, so the times and frequencies they cover are the same.
 */
object Chords {
    const val ALGORITHM = 1
    private val NAMES = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val LABELS = NAMES + NAMES.map { "${it}m" } + "" // "" = no chord
    private const val CHANGE = 0.12
    private const val QUIET = 0.08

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
        val frame = 8192 * rate / 22050
        require(frame and (frame - 1) == 0) { "rate must be 22050 or 44100" }
        val hop = frame / 4
        val (times, values) = chroma(signal, rate, frame, hop)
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

    /** Frame centre times and a 12-bin chroma per frame (pitch classes from C), as chords.chroma. */
    private fun chroma(input: FloatArray, rate: Int, frame: Int, hop: Int): Pair<DoubleArray, Array<DoubleArray>> {
        val signal = if (input.size < frame) input.copyOf(frame) else input
        val count = 1 + (signal.size - frame) / hop
        val window = DoubleArray(frame) { 0.5 - 0.5 * cos(2 * PI * it / (frame - 1)) } // np.hanning
        val classes = IntArray(frame / 2 + 1) { bin ->
            val freq = bin.toDouble() * rate / frame
            if (freq < 55 || freq > 2000) -1 else Math.floorMod(Math.rint(12 * ln(freq / 440.0) / ln(2.0)).toInt() + 9, 12)
        }
        val re = DoubleArray(frame)
        val im = DoubleArray(frame)
        val values = Array(count) { f ->
            for (i in 0 until frame) { re[i] = signal[f * hop + i] * window[i]; im[i] = 0.0 }
            fft(re, im)
            DoubleArray(12).also { row ->
                for (bin in classes.indices) if (classes[bin] >= 0) row[classes[bin]] += sqrt(sqrt(re[bin] * re[bin] + im[bin] * im[bin]))
            }
        }
        return DoubleArray(count) { (it * hop + frame / 2).toDouble() / rate } to values
    }

    /** In-place radix-2 FFT, its twiddles computed once per size. */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        val (cosines, sines) = twiddles.getOrPut(n) { DoubleArray(n / 2) { cos(-2 * PI * it / n) } to DoubleArray(n / 2) { sin(-2 * PI * it / n) } }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { re[i] = re[j].also { re[j] = re[i] }; im[i] = im[j].also { im[j] = im[i] } }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            for (start in 0 until n step size) for (k in 0 until half) {
                val c = cosines[k * step]
                val s = sines[k * step]
                val a = start + k
                val b = a + half
                val tr = re[b] * c - im[b] * s
                val ti = re[b] * s + im[b] * c
                re[b] = re[a] - tr; im[b] = im[a] - ti
                re[a] += tr; im[a] += ti
            }
            size *= 2
        }
    }

    private val twiddles = java.util.concurrent.ConcurrentHashMap<Int, Pair<DoubleArray, DoubleArray>>()
}
