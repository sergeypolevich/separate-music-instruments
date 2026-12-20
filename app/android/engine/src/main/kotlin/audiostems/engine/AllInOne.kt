package audiostems.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Song sections (the desktop's audio_stems/sections.py) on the phone: the four stems' spectrograms, two of the
 * eight All-In-One models through ONNX Runtime (tools/android_models/export_sections.py), and the boundaries and labels
 * from their mean, as sections.sections finds them.
 */
object AllInOne {
    const val ALGORITHM = "all-in-one-2"
    const val RATE = 44100
    const val BANDS = 81
    /** The models a phone runs, one at a time (the memory of one). */
    val MODELS = listOf("sections_4.onnx", "sections_6.onnx")
    private val LABELS = listOf("start", "end", "intro", "outro", "break", "bridge", "inst", "solo", "verse", "chorus")
    private const val OUTPUTS = 13 // beat, downbeat, boundary and the ten labels
    private const val FPS = 100
    private const val HOP = 441
    private const val NFFT = 2048

    private val window = DoubleArray(NFFT) { 0.5 - 0.5 * cos(2 * PI * it / (NFFT - 1)) } // np.hanning: symmetric
    private val fft = Fft(NFFT)

    /** sections.filters: 81 triangles on the semitones from 30 Hz to 17 kHz, each its first bin and its weights. */
    private val bank: List<Pair<Int, DoubleArray>> = run {
        val bins = DoubleArray(NFFT / 2) { it * RATE.toDouble() / NFFT }
        val notes = (floor(log2(30.0 / 440) * 12).toInt() until ceil(log2(17000.0 / 440) * 12).toInt())
            .map { 440 * 2.0.pow(it / 12.0) }.filter { it in 30.0..17000.0 }
        val at = notes.map { f ->
            val i = bins.indexOfFirst { it >= f }.let { if (it < 0) bins.size else it }.coerceIn(1, bins.size - 1)
            if (f - bins[i - 1] < bins[i] - f) i - 1 else i
        }.distinct().sorted()
        (0 until at.size - 2).map { k ->
            var (a, c, z) = Triple(at[k], at[k + 1], at[k + 2])
            if (z - a < 2) { c = a; z = a + 1 }
            val row = DoubleArray(z - a) { j -> if (j < c - a) j.toDouble() / (c - a) else 1 - (j - (c - a)).toDouble() / (z - c) }
            val sum = row.sum()
            a to DoubleArray(row.size) { row[it] / sum }
        }
    }

    /** sections.spectrogram: one stem, mono at 44.1 kHz -> frames (100 a second) x 81 log-filtered magnitudes. */
    fun spectrogram(signal: FloatArray): FloatArray {
        val frames = (signal.size + HOP - 1) / HOP
        val out = FloatArray(frames * BANDS)
        val re = DoubleArray(NFFT)
        val im = DoubleArray(NFFT)
        val magnitude = DoubleArray(NFFT / 2)
        for (i in 0 until frames) {
            val start = i * HOP - NFFT / 2
            for (k in 0 until NFFT) {
                val s = start + k
                re[k] = if (s >= 0 && s < signal.size) signal[s] * window[k] else 0.0
                im[k] = 0.0
            }
            fft.run(re, im, false)
            for (k in magnitude.indices) magnitude[k] = hypot(re[k], im[k])
            for ((band, filter) in bank.withIndex()) {
                val (first, weights) = filter
                var sum = 0.0
                for (j in weights.indices) sum += weights[j] * magnitude[first + j]
                out[i * BANDS + band] = log10(sum + 1).toFloat()
            }
        }
        return out
    }

    /** The models' mean logits (frames x 13) for bass, drums, other and vocals' spectrograms, one after another in
     *  [spect]; each model is read by [models] just before it runs and freed after; [progress] after each, 0 to 1. */
    fun logits(spect: FloatArray, frames: Int, models: List<() -> ByteArray>, progress: (Double) -> Unit = {}): FloatArray {
        val environment = OrtEnvironment.getEnvironment()
        val total = FloatArray(frames * OUTPUTS)
        for ((done, model) in models.withIndex()) {
            val session = environment.createSession(model(), OrtSession.SessionOptions().apply {
                setCPUArenaAllocator(false)
                setMemoryPatternOptimization(false)
            })
            try {
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(spect), longArrayOf(4, frames.toLong(), BANDS.toLong())).use { input ->
                    session.run(mapOf("spect" to input)).use { result ->
                        val found = (result.get(0) as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                        for (k in total.indices) total[k] += found[k]
                    }
                }
            } finally {
                session.close()
            }
            progress((done + 1.0) / models.size)
        }
        for (k in total.indices) total[k] /= models.size
        return total
    }

    /** The sections (start and end seconds from the file's start, label) from the mean logits. */
    fun sections(logits: FloatArray): List<Triple<Double, Double, String>> {
        val frames = logits.size / OUTPUTS
        val boundary = DoubleArray(frames) { 1 / (1 + exp(-logits[it * OUTPUTS + 2].toDouble())) }
        val labels = Array(frames) { t ->
            val row = DoubleArray(LABELS.size) { logits[t * OUTPUTS + 3 + it].toDouble() }
            val top = row.max()
            for (k in row.indices) row[k] = exp(row[k] - top)
            val sum = row.sum()
            DoubleArray(row.size) { row[it] / sum }
        }
        return parts(boundary, labels)
    }

    /** sections.sections: boundaries where the probability is a local peak (±0.48 s) above the mean of the 12 s before
     *  and after; each part labelled by its mean label probabilities; "start" and "end" join the part beside them, and
     *  parts with the same label in a row become one. */
    fun parts(boundary: DoubleArray, labels: Array<DoubleArray>): List<Triple<Double, Double, String>> {
        val n = boundary.size
        if (n == 0) return emptyList()
        val p = DoubleArray(n) { i ->
            var peak = Double.NEGATIVE_INFINITY
            for (j in max(0, i - 48)..min(n - 1, i + 48)) peak = max(peak, boundary[j])
            if (boundary[i] == peak) boundary[i] else 0.0
        }
        val w = 12 * FPS
        val total = DoubleArray(n + 1).also { for (i in 0 until n) it[i + 1] = it[i] + p[i] }
        val found = (1 until n).filter { i ->
            if (p[i] <= 0) return@filter false
            var widest = 0.0
            for (j in max(0, i - w)..min(n - 1, i + w)) widest = max(widest, p[j])
            val around = (total[i] - total[max(0, i - w)] + total[min(n, i + w + 1)] - total[i + 1]) / (2 * w)
            p[i] == widest && p[i] - around > 0
        }
        val edges = listOf(0) + found + n
        var parts = edges.zipWithNext { a, z ->
            val sum = DoubleArray(LABELS.size)
            for (t in a until z) for (k in sum.indices) sum[k] += labels[t][k]
            Triple(a, z, LABELS[sum.indices.maxBy { sum[it] }])
        }
        if (parts.size > 1 && parts[0].third == "start") parts = listOf(parts[1].copy(first = parts[0].first)) + parts.drop(2)
        if (parts.size > 1 && parts.last().third == "end") parts = parts.dropLast(2) + parts[parts.size - 2].copy(second = parts.last().second)
        val merged = mutableListOf<Triple<Int, Int, String>>()
        for (part in parts) {
            if (merged.isNotEmpty() && merged.last().third == part.third) merged[merged.size - 1] = merged.last().copy(second = part.second)
            else merged += part
        }
        return merged.map { (a, z, label) -> Triple(a.toDouble() / FPS, z.toDouble() / FPS, label) }
    }
}
