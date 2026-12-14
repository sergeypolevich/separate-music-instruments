package audiostems.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** HTDemucs's STFT and its inverse, as `spec` and `ispec` in tools/android_models/export_htdemucs.py. */
object Spectrogram {
    const val SEGMENT = 343_980 // 7.8 s at 44.1 kHz, the length the model was trained on
    const val NFFT = 4096
    const val HOP = 1024
    const val BINS = NFFT / 2 // the top bin is dropped
    const val FRAMES = (SEGMENT + HOP - 1) / HOP // 336
    private const val PAD = HOP / 2 * 3
    private const val ALL_FRAMES = FRAMES + 4 // the model keeps frames 2 until FRAMES + 2

    private val window = DoubleArray(NFFT) { 0.5 - 0.5 * cos(2 * PI * it / NFFT) } // periodic Hann
    private val cosTable = DoubleArray(NFFT / 2) { cos(-2 * PI * it / NFFT) }
    private val sinTable = DoubleArray(NFFT / 2) { sin(-2 * PI * it / NFFT) }
    private val bitReversed = IntArray(NFFT).also { table ->
        val bits = Integer.numberOfTrailingZeros(NFFT)
        for (i in 0 until NFFT) table[i] = Integer.reverse(i) ushr (32 - bits)
    }

    // The window's overlapped energy over the inverse's output, as torch.istft divides by it.
    private val envelope = DoubleArray(NFFT + HOP * (ALL_FRAMES - 1)).also { e ->
        for (f in 0 until ALL_FRAMES) for (i in 0 until NFFT) e[f * HOP + i] += window[i] * window[i]
    }

    /** In-place radix-2 FFT; [inverse] runs it with the opposite sign and no 1/n. */
    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until NFFT) {
            val j = bitReversed[i]
            if (j > i) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var size = 2
        while (size <= NFFT) {
            val half = size / 2
            val step = NFFT / size
            for (start in 0 until NFFT step size) for (k in 0 until half) {
                val c = cosTable[k * step]
                val s = if (inverse) -sinTable[k * step] else sinTable[k * step]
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

    /** numpy's `mode="reflect"`: the edge sample is not repeated. */
    private fun reflect(i: Int, n: Int): Int {
        var k = i
        while (k < 0 || k >= n) k = if (k < 0) -k else 2 * (n - 1) - k
        return k
    }

    /** Two channels of SEGMENT samples -> (4, BINS, FRAMES): left real, left imaginary, right real, right imaginary. */
    fun spec(left: FloatArray, right: FloatArray): FloatArray {
        val out = FloatArray(4 * BINS * FRAMES)
        val re = DoubleArray(NFFT)
        val im = DoubleArray(NFFT)
        val padded = SEGMENT + PAD + PAD + FRAMES * HOP - SEGMENT // HTDemucs's own padding
        val scale = 1 / sqrt(NFFT.toDouble())
        for ((channel, x) in listOf(left, right).withIndex()) {
            for (frame in 0 until FRAMES) {
                val first = (frame + 2) * HOP - NFFT / 2 // the frame start in the padded signal, after stft's centring
                for (i in 0 until NFFT) {
                    val inPadded = reflect(first + i, padded) // stft's centring reflects the padded signal
                    re[i] = x[reflect(inPadded - PAD, SEGMENT)] * window[i]
                    im[i] = 0.0
                }
                fft(re, im, inverse = false)
                for (bin in 0 until BINS) {
                    out[((channel * 2) * BINS + bin) * FRAMES + frame] = (re[bin] * scale).toFloat()
                    out[((channel * 2 + 1) * BINS + bin) * FRAMES + frame] = (im[bin] * scale).toFloat()
                }
            }
        }
        return out
    }

    /** One source's (4, BINS, FRAMES) block of the model's spectral output, from [offset] -> two channels of SEGMENT. */
    fun ispec(m: FloatArray, offset: Int, left: FloatArray, right: FloatArray) {
        val re = DoubleArray(NFFT)
        val im = DoubleArray(NFFT)
        val length = HOP * FRAMES + 2 * PAD
        val scale = sqrt(NFFT.toDouble()) / NFFT // torch's normalisation over numpy's 1/n
        val sum = DoubleArray(length)
        for ((channel, out) in listOf(left, right).withIndex()) {
            sum.fill(0.0)
            for (frame in 0 until ALL_FRAMES) {
                val source = frame - 2 // two zero frames each side
                for (bin in 0..BINS) {
                    val inside = source in 0 until FRAMES && bin < BINS
                    val r = if (inside) m[offset + ((channel * 2) * BINS + bin) * FRAMES + source].toDouble() else 0.0
                    val i = if (inside && bin > 0) m[offset + ((channel * 2 + 1) * BINS + bin) * FRAMES + source].toDouble() else 0.0
                    re[bin] = r; im[bin] = i
                    if (bin in 1 until BINS) { re[NFFT - bin] = r; im[NFFT - bin] = -i }
                }
                fft(re, im, inverse = true)
                val start = frame * HOP - NFFT / 2 // the frame in the output, before stft's centring is cut
                for (i in 0 until NFFT) {
                    val at = start + i
                    if (at in 0 until length) sum[at] += re[i] * scale * window[i]
                }
            }
            for (i in 0 until SEGMENT) out[i] = (sum[i + PAD] / envelope[i + PAD + NFFT / 2]).toFloat()
        }
    }
}
