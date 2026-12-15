package audiostems.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/**
 * BS-RoFormer SW («Improve quality»), as `spec`, `ispec`, `starts`, `weights` and `separate` in
 * tools/android_models/export_bs_roformer.py: the song brought to a peak of 0.5 as the desktop's separator does, 9.3 s
 * windows every 1/1.1 of a window (the last one moved back to end with the song), each window's spectrum through
 * [masks] (the ONNX network: features (FRAMES, FEATURES) -> six stems' masks), the windows joined with Tukey weights.
 * Stems leave through the sink, at the song's own level, once no later window adds to them.
 */
class Roformer(private val masks: (FloatArray) -> FloatArray) {
    private val transform = Fft(NFFT)

    fun separate(frames: Int, source: Source, sink: Sink, progress: (Double) -> Unit = {}) {
        val level = INPUT_PEAK / peak(frames, source).let { if (it > 0) it else 1f }
        val length = maxOf(frames, CHUNK) // a song under one window is padded with silence
        val starts = starts(length)
        val sum = Array(STEMS) { Array(2) { FloatArray(CHUNK) } }
        val total = FloatArray(CHUNK)
        val left = FloatArray(CHUNK)
        val right = FloatArray(CHUNK)
        val wave = Array(STEMS) { Array(2) { FloatArray(CHUNK) } }
        val out = Array(STEMS) { Array(2) { FloatArray(CHUNK) } }
        var base = 0 // the song's sample at index 0 of the sums
        for ((index, start) in starts.withIndex()) {
            left.fill(0f); right.fill(0f)
            val count = (minOf(start + CHUNK, frames) - start).coerceAtLeast(0)
            if (count > 0) source.read(start, count, left, right, 0)
            for (i in 0 until count) { left[i] *= level; right[i] *= level }
            val features = spec(left, right)
            ispec(features, masks(features), wave)
            val at = start - base
            for (s in 0 until STEMS) for (c in 0 until 2) {
                val acc = sum[s][c]
                val w = wave[s][c]
                for (i in 0 until CHUNK) acc[at + i] += WEIGHTS[i] * w[i]
            }
            for (i in 0 until CHUNK) total[at + i] += WEIGHTS[i]
            // samples before the next window's start are final
            val until = minOf(if (index == starts.lastIndex) start + CHUNK else starts[index + 1], frames)
            val done = (until - base).coerceAtLeast(0)
            if (done > 0) {
                for (s in 0 until STEMS) for (c in 0 until 2) for (i in 0 until done) {
                    out[s][c][i] = sum[s][c][i] / maxOf(total[i], 1e-10f) / level
                }
                sink.write(out, done)
            }
            for (acc in sum.flatMap { it.asList() } + listOf(total)) {
                acc.copyInto(acc, 0, done, CHUNK)
                acc.fill(0f, CHUNK - done, CHUNK)
            }
            base += done
            progress((index + 1).toDouble() / starts.size)
        }
    }

    private fun peak(frames: Int, source: Source): Float {
        val left = FloatArray(CHUNK)
        val right = FloatArray(CHUNK)
        var peak = 0f
        for (start in 0 until frames step CHUNK) {
            val count = minOf(CHUNK, frames - start)
            source.read(start, count, left, right, 0)
            for (i in 0 until count) peak = maxOf(peak, abs(left[i]), abs(right[i]))
        }
        return peak
    }

    /** Two channels of CHUNK samples -> (FRAMES, FEATURES): torch.stft (centred, reflected), bins x channels x re/im. */
    fun spec(left: FloatArray, right: FloatArray): FloatArray {
        val out = FloatArray(FRAMES * FEATURES)
        val re = DoubleArray(NFFT)
        val im = DoubleArray(NFFT)
        for ((channel, x) in listOf(left, right).withIndex()) {
            for (frame in 0 until FRAMES) {
                val first = frame * HOP - NFFT / 2
                for (i in 0 until NFFT) {
                    re[i] = x[reflect(first + i, CHUNK)] * WINDOW[i]
                    im[i] = 0.0
                }
                transform.run(re, im, inverse = false)
                val row = frame * FEATURES
                for (bin in 0 until BINS) {
                    out[row + (bin * 2 + channel) * 2] = re[bin].toFloat()
                    out[row + (bin * 2 + channel) * 2 + 1] = im[bin].toFloat()
                }
            }
        }
        return out
    }

    /** The spectrum times each stem's complex mask (STEMS, FRAMES, FEATURES), back to CHUNK samples: torch.istft. */
    fun ispec(features: FloatArray, masks: FloatArray, into: Array<Array<FloatArray>>) {
        val re = DoubleArray(NFFT)
        val im = DoubleArray(NFFT)
        val sum = DoubleArray(CHUNK + NFFT)
        for (s in 0 until STEMS) for (channel in 0 until 2) {
            sum.fill(0.0)
            for (frame in 0 until FRAMES) {
                val row = frame * FEATURES
                val mrow = (s * FRAMES + frame) * FEATURES
                for (bin in 0 until BINS) {
                    val k = (bin * 2 + channel) * 2
                    val zr = features[row + k].toDouble(); val zi = features[row + k + 1].toDouble()
                    val mr = masks[mrow + k].toDouble(); val mi = masks[mrow + k + 1].toDouble()
                    re[bin] = zr * mr - zi * mi
                    im[bin] = if (bin == 0 || bin == BINS - 1) 0.0 else zr * mi + zi * mr // irfft ignores these
                    if (bin in 1 until BINS - 1) { re[NFFT - bin] = re[bin]; im[NFFT - bin] = -im[bin] }
                }
                transform.run(re, im, inverse = true)
                val start = frame * HOP
                for (i in 0 until NFFT) sum[start + i] += re[i] / NFFT * WINDOW[i]
            }
            val target = into[s][channel]
            for (i in 0 until CHUNK) target[i] = (sum[i + NFFT / 2] / ENVELOPE[i + NFFT / 2]).toFloat()
        }
    }

    companion object {
        const val NFFT = 2048
        const val HOP = 512
        const val FRAMES = 801
        const val CHUNK = HOP * (FRAMES - 1) // 409600 samples, 9.29 s
        const val BINS = NFFT / 2 + 1
        const val FEATURES = BINS * 2 * 2
        const val STEMS = 6
        const val OVERLAP = 1.1
        const val INPUT_PEAK = 0.5f // separator.py's _INPUT_PEAK
        val NAMES = listOf("bass", "drums", "other", "vocals", "guitar", "piano") // the masks' order
        private val WINDOW = DoubleArray(NFFT) { 0.5 - 0.5 * cos(2 * PI * it / NFFT) } // periodic Hann
        private val ENVELOPE = DoubleArray(CHUNK + NFFT).also { e ->
            for (f in 0 until FRAMES) for (i in 0 until NFFT) e[f * HOP + i] += WINDOW[i] * WINDOW[i]
        }
        private val STEP = (CHUNK / OVERLAP).toInt()

        /** scipy's tukey(CHUNK, alpha) with separator.py's alpha: flat, falling to 0 over the overlap. */
        val WEIGHTS = FloatArray(CHUNK).also { w ->
            val alpha = 2.0 * (CHUNK - STEP) / (CHUNK - 1)
            val width = alpha * (CHUNK - 1) / 2
            for (i in 0 until CHUNK) {
                val n = minOf(i, CHUNK - 1 - i).toDouble()
                w[i] = (if (n < width) 0.5 * (1 + cos(PI * (-1 + n / width))) else 1.0).toFloat()
            }
        }

        /** audio-separator's window starts with a whole step: the last window ends with the song. */
        fun starts(length: Int): List<Int> {
            val out = mutableListOf<Int>()
            var offset = 0
            while (offset < length) {
                if (offset + CHUNK >= length) {
                    val tail = maxOf(length - CHUNK, 0)
                    if (out.isEmpty() || out.last() != tail) out += tail
                    break
                }
                out += offset
                offset += STEP
            }
            return out
        }

        private fun reflect(i: Int, n: Int): Int {
            var k = i
            while (k < 0 || k >= n) k = if (k < 0) -k else 2 * (n - 1) - k
            return k
        }
    }
}
